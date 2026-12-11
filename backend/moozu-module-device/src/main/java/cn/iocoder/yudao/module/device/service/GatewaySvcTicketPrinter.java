package cn.iocoder.yudao.module.device.service;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.module.device.dal.dataobject.DeviceDO;
import cn.iocoder.yudao.module.device.dal.mysql.DeviceMapper;
import cn.iocoder.yudao.module.device.enums.DeviceType;
import cn.iocoder.yudao.module.device.framework.DeviceProperties;
import cn.iocoder.yudao.module.roomsvc.dal.dataobject.SvcOrderDO;
import cn.iocoder.yudao.module.roomsvc.dal.dataobject.SvcTicketDO;
import cn.iocoder.yudao.module.roomsvc.service.SvcOrderService;
import cn.iocoder.yudao.module.roomsvc.service.SvcTicketPrinter;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 包房服务出品单经门店网关打印（G3，实现包房服务扩展点 {@link SvcTicketPrinter}）。
 *
 * <p>门店登记了网关（GATEWAY、未吊销；多台取最近在线）时，把出品单经设备通道下发 {@code svc.ticket} 事件给网关自身，
 * 网关按自己的档口 → 打印机配置（{@code ops.stationPrinters} / {@code ops.ticketPrinter}）打印。网关离线本地下单时也在
 * 同一处打印，两条路径共用一份"已打印"记录（点单幂等键 + 档口），先到的打印、后到的不再打：顾客在线点单超时但云端已成功、
 * 又用同一幂等键经网关下单时，后厨只收到一张出品单。
 *
 * <p>确认与重发（事件通道 QoS0，断网瞬间在途的事件会丢）：下发后出品单仍是待出品、任务号 {@code svct-<出品单编号>}；
 * 网关处理后上行 {@code svc.ticket.done}（PRINTED / DUPLICATE → 标记已打印；NO_PRINTER → 停止重发、留在档口列表），
 * 网关的上行有本地缓冲、断网恢复后补报。网关每次来轮询时（{@link DevicePolledEvent}，惰性收敛、不需要定时任务），
 * 把下发超过 {@code moozu.device.resend-after-ms}、还没确认、在事件有效期内的出品单按同一消息 ID 重发（网关按消息 ID 与点单键双重幂等）。
 *
 * <p>门店没有网关或 {@code moozu.device.svc-ticket-via-gateway=false} 时返回 null，出品单只进档口待出品列表（与原来相同）。
 * 网关重放的离线点单不会走到这里（包房服务按 printedRef 标记"网关已打印"）；同键点单云端已有时直接返回原单、不再建出品单。
 */
@Slf4j
@Service
public class GatewaySvcTicketPrinter implements SvcTicketPrinter {

    /** 设备通道事件类型：网关按点单键 + 档口去重后打印 */
    public static final String EVENT_TYPE = "svc.ticket";
    /** 网关回报 */
    public static final String DONE_TYPE = "svc.ticket.done";
    /** 任务号 / 消息 ID 前缀 */
    public static final String REF_PREFIX = "svct-";
    /** 网关回报档口没有打印机：停止重发，出品单留在档口待出品列表 */
    public static final String REF_NO_PRINTER = "gw-no-printer";

    @Resource
    private DeviceMapper deviceMapper;
    @Resource
    private DeviceProperties deviceProperties;
    @Resource
    private DeviceUplinkService deviceUplinkService;
    @Resource
    private SvcOrderService svcOrderService;

    /** 每台网关上次重发检查的时间（本实例内节流；多实例各自节流，网关按消息 ID 幂等） */
    private final Map<Long, Long> lastResendCheck = new ConcurrentHashMap<>();

    @Override
    public String print(SvcTicketDO ticket) {
        return print(ticket, null);
    }

    @Override
    public String print(SvcTicketDO ticket, SvcOrderDO order) {
        if (!deviceProperties.isSvcTicketViaGateway() || ticket == null || ticket.getId() == null) {
            return null;
        }
        DeviceDO gateway = GatewayGuestPassService.pickGateway(deviceMapper.selectActiveByType(DeviceType.GATEWAY.name()));
        if (gateway == null) {
            return null;
        }
        String msgId = REF_PREFIX + ticket.getId();
        svcOrderService.markTicketDispatched(ticket.getId(), msgId);
        deviceUplinkService.sendEvent(gateway, msgId, EVENT_TYPE, payload(ticket, order));
        log.info("[svcTicket] 出品单 {} 下发网关 {}（点单 {}）", ticket.getId(), gateway.getDeviceCode(), ticket.getOrderId());
        // 异步确认：网关回报 svc.ticket.done 后标记已打印
        return null;
    }

    /** 网关回报（设备上行事件，已在设备所属租户 / 门店上下文中，已按消息 ID 去重） */
    @EventListener
    public void onDeviceUplink(DeviceUplinkEvent event) {
        if (!DONE_TYPE.equals(event.type()) || !(event.payload() instanceof Map<?, ?> p)) {
            return;
        }
        String msgId = String.valueOf(p.get("msgId"));
        Long ticketId = ticketIdOf(msgId);
        if (ticketId == null) {
            return;
        }
        String status = String.valueOf(p.get("status"));
        switch (status) {
            case "PRINTED", "DUPLICATE" -> svcOrderService.confirmTicketPrinted(ticketId, msgId);
            case "NO_PRINTER" -> svcOrderService.markTicketDispatched(ticketId, REF_NO_PRINTER);
            default -> log.warn("[svcTicket] 网关 {} 出品单 {} 处理失败：{}（稍后重发）", event.deviceCode(), ticketId, status);
        }
    }

    /** 网关来轮询：重发已下发、还没确认的出品单（惰性收敛） */
    @EventListener
    public void onDevicePolled(DevicePolledEvent event) {
        DeviceDO gateway = event.device();
        if (!deviceProperties.isSvcTicketViaGateway() || gateway == null
                || !DeviceType.GATEWAY.name().equals(gateway.getDeviceType())) {
            return;
        }
        long now = System.currentTimeMillis();
        long interval = Math.max(1_000, deviceProperties.getResendAfterMs());
        Long last = lastResendCheck.get(gateway.getId());
        if (last != null && now - last < interval) {
            return;
        }
        lastResendCheck.put(gateway.getId(), now);
        resendUnconfirmed(gateway);
    }

    /** @return 重发条数 */
    int resendUnconfirmed(DeviceDO gateway) {
        List<SvcTicketDO> tickets = svcOrderService.listUnconfirmedTickets(REF_PREFIX, deviceProperties.getResendAfterMs(),
                deviceProperties.getEventTtlMs());
        if (tickets.isEmpty()) {
            return 0;
        }
        Map<Long, SvcOrderDO> orders = new HashMap<>();
        for (SvcTicketDO t : tickets) {
            SvcOrderDO order = orders.computeIfAbsent(t.getOrderId(), svcOrderService::get);
            deviceUplinkService.sendEvent(gateway, REF_PREFIX + t.getId(), EVENT_TYPE, payload(t, order));
        }
        log.info("[svcTicket] 网关 {} 还没确认的出品单重发 {} 张", gateway.getDeviceCode(), tickets.size());
        return tickets.size();
    }

    static Long ticketIdOf(String msgId) {
        if (msgId == null || !msgId.startsWith(REF_PREFIX)) {
            return null;
        }
        try {
            return Long.parseLong(msgId.substring(REF_PREFIX.length()));
        } catch (NumberFormatException e) {
            return null;
        }
    }

    /** 点单幂等键（与网关离线点单同一个：顾客 g:<会话>:<客户端键>、员工经网关转发的网关编号）；没有键用 order:<点单编号> */
    static String orderKey(SvcTicketDO ticket, SvcOrderDO order) {
        if (order != null && StrUtil.isNotBlank(order.getIdempotencyKey())) {
            return order.getIdempotencyKey();
        }
        return "order:" + ticket.getOrderId();
    }

    static Map<String, Object> payload(SvcTicketDO ticket, SvcOrderDO order) {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("orderKey", orderKey(ticket, order));
        p.put("orderId", String.valueOf(ticket.getOrderId()));
        p.put("station", ticket.getStation());
        p.put("title", "出品单 " + ticket.getStation());
        List<String> lines = Arrays.stream(StrUtil.blankToDefault(ticket.getContent(), "").split("\n"))
                .filter(StrUtil::isNotBlank).toList();
        p.put("lines", lines);
        return p;
    }

}
