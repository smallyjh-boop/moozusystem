package cn.iocoder.yudao.module.pay.service;

import cn.hutool.core.util.IdUtil;
import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.module.device.dal.dataobject.DeviceDO;
import cn.iocoder.yudao.module.device.enums.DeviceType;
import cn.iocoder.yudao.module.device.service.DeviceRegistryService;
import cn.iocoder.yudao.module.device.service.DeviceUplinkEvent;
import cn.iocoder.yudao.module.device.service.DeviceUplinkService;
import cn.iocoder.yudao.module.pay.dal.dataobject.MoozuPayPrintJobDO;
import cn.iocoder.yudao.module.pay.dal.dataobject.MoozuPayPrintTemplateDO;
import cn.iocoder.yudao.module.pay.dal.dataobject.MoozuPayRefundDO;
import cn.iocoder.yudao.module.pay.dal.mysql.MoozuPayPrintJobMapper;
import cn.iocoder.yudao.module.pay.dal.mysql.MoozuPayPrintTemplateMapper;
import cn.iocoder.yudao.module.pay.dal.mysql.MoozuPayRefundMapper;
import cn.iocoder.yudao.module.pay.framework.MoozuPayMethods;
import cn.iocoder.yudao.module.pay.service.MoozuReceiptTemplate.Row;
import cn.iocoder.yudao.module.store.dal.dataobject.RoomDO;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import cn.iocoder.yudao.module.store.dal.mysql.RoomMapper;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillItemDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillPaymentDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.RoomOccupancyDO;
import cn.iocoder.yudao.module.trade.dal.mysql.RoomOccupancyMapper;
import cn.iocoder.yudao.module.trade.service.bill.BillService;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.*;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.pay.enums.MoozuPayErrorCodes.*;

/**
 * 小票打印：模板（品牌级，没有用内置默认）+ 数据 → 文本行 → 经设备通道下发 printer.print 给打印机（门店网关代管的 ESC/POS 打印机），
 * 打印机回报 printer.done（设备上行事件）后任务完成。门店没有可用打印机时只生成预览（任务状态 PREVIEW）。
 * 事件通道是 QoS0：没回报的任务可重打（同一消息 ID，打印机按 ID 幂等）。
 */
@Slf4j
@Service
public class MoozuPrintService {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    @Resource
    private MoozuPayPrintTemplateMapper moozuPayPrintTemplateMapper;
    @Resource
    private MoozuPayPrintJobMapper moozuPayPrintJobMapper;
    @Resource
    private MoozuPayRefundMapper moozuPayRefundMapper;
    @Resource
    private MoozuCashierShiftService moozuCashierShiftService;
    @Resource
    private MoozuPayStoreContext moozuPayStoreContext;
    @Resource
    private BillService billService;
    @Resource
    private RoomOccupancyMapper roomOccupancyMapper;
    @Resource
    private RoomMapper roomMapper;
    @Resource
    private DeviceRegistryService deviceRegistryService;
    @Resource
    private DeviceUplinkService deviceUplinkService;

    public record Rendered(String templateType, Long refId, String title, List<String> lines) {
    }

    public record TemplateView(String templateType, String content, boolean custom) {
    }

    // ==================== 模板 ====================

    public List<TemplateView> listTemplates() {
        List<TemplateView> out = new ArrayList<>();
        for (String type : List.of("SETTLE_BILL", "RECEIPT", "SHIFT")) {
            MoozuPayPrintTemplateDO t = moozuPayPrintTemplateMapper.selectByType(type);
            out.add(new TemplateView(type, t == null ? MoozuReceiptTemplate.defaultTemplate(type) : t.getContent(), t != null));
        }
        return out;
    }

    public TemplateView saveTemplate(String type, String content) {
        validateType(type);
        List<String> unknown = MoozuReceiptTemplate.unknownVars(content);
        if (!unknown.isEmpty() || content.length() > 4000) {
            throw exception(PRINT_TEMPLATE_INVALID, unknown.isEmpty() ? "超过 4000 字" : "未知变量 " + unknown);
        }
        MoozuPayPrintTemplateDO t = moozuPayPrintTemplateMapper.selectByType(type);
        if (t == null) {
            t = new MoozuPayPrintTemplateDO();
            t.setTemplateType(type);
            t.setContent(content);
            moozuPayPrintTemplateMapper.insert(t);
        } else {
            t.setContent(content);
            moozuPayPrintTemplateMapper.updateById(t);
        }
        return new TemplateView(type, content, true);
    }

    // ==================== 渲染 ====================

    public Rendered preview(String type, Long refId) {
        validateType(type);
        StoreDO store = moozuPayStoreContext.store();
        MoozuPayPrintTemplateDO t = moozuPayPrintTemplateMapper.selectByType(type);
        String content = t == null ? MoozuReceiptTemplate.defaultTemplate(type) : t.getContent();
        Map<String, String> s = new HashMap<>();
        Map<String, List<Row>> l = new HashMap<>();
        s.put("storeName", store.getName());
        s.put("currency", store.getCurrency());
        ZoneId zone = ZoneId.of(StrUtil.blankToDefault(store.getTimezone(), "UTC"));
        s.put("printTime", local(moozuPayStoreContext.nowUtc(), zone));
        String title;
        if ("SHIFT".equals(type)) {
            title = "交班单";
            fillShift(refId, store, zone, s, l);
        } else {
            title = "SETTLE_BILL".equals(type) ? "结账单" : "收款小票";
            fillBill(refId, store, s, l);
        }
        s.put("title", title);
        List<String> lines = new ArrayList<>();
        for (String line : MoozuReceiptTemplate.render(content, s, l)) {
            lines.addAll(Arrays.asList(line.split("\n", -1)));
        }
        return new Rendered(type, refId, title, lines);
    }

    private void fillBill(Long billId, StoreDO store, Map<String, String> s, Map<String, List<Row>> l) {
        BillDO bill = billService.getBill(billId);
        if (bill == null) {
            throw exception(cn.iocoder.yudao.module.trade.enums.TradeErrorCodes.BILL_NOT_EXISTS);
        }
        String cur = bill.getCurrency();
        s.put("billNo", String.valueOf(bill.getId()));
        s.put("businessDate", String.valueOf(bill.getBusinessDate()));
        s.put("amountDue", MoozuReceiptTemplate.money(bill.getAmountDue(), cur));
        s.put("paidAmount", MoozuReceiptTemplate.money(bill.getPaidAmount(), cur));
        List<RoomOccupancyDO> segs = roomOccupancyMapper.selectListBySessions(List.of(bill.getSessionId()));
        String roomNo = "";
        if (!segs.isEmpty()) {
            RoomDO room = roomMapper.selectById(segs.getLast().getRoomId());
            roomNo = room == null ? "" : room.getRoomNo();
        }
        s.put("roomNo", roomNo);
        List<Row> items = new ArrayList<>();
        for (BillItemDO i : billService.getItems(bill.getSessionId())) {
            String name = i.getQuantity() != null && Math.abs(i.getQuantity()) > 1 ? i.getName() + " x" + i.getQuantity() : i.getName();
            items.add(new Row(name, MoozuReceiptTemplate.money(i.getAmount(), cur)));
        }
        l.put("items", items);
        List<Row> payments = new ArrayList<>();
        for (BillPaymentDO p : billService.getPayments(bill.getId())) {
            if (p.getAmount() > 0) {
                payments.add(new Row(MoozuPayMethods.displayName(p.getMethod()), MoozuReceiptTemplate.money(p.getAmount(), cur)));
            }
        }
        l.put("payments", payments);
        List<Row> refunds = new ArrayList<>();
        long refunded = 0;
        for (MoozuPayRefundDO r : moozuPayRefundMapper.selectListByBillId(bill.getId())) {
            if ("SUCCESS".equals(r.getStatus())) {
                refunds.add(new Row("退款-" + MoozuPayMethods.displayName(r.getMethod()), "-" + MoozuReceiptTemplate.money(r.getAmount(), cur)));
                refunded += r.getAmount();
            }
        }
        l.put("refunds", refunds);
        s.put("refundedAmount", MoozuReceiptTemplate.money(refunded, cur));
        long gross = payments.isEmpty() ? 0 : billService.getPayments(bill.getId()).stream()
                .mapToLong(BillPaymentDO::getAmount).filter(a -> a > 0).sum();
        // 撤销收款（结账中退款）的负数行已体现在退款里，实收 = 正数收款 − 成功退款
        s.put("netAmount", MoozuReceiptTemplate.money(gross - refunded, cur));
    }

    private void fillShift(Long shiftId, StoreDO store, ZoneId zone, Map<String, String> s, Map<String, List<Row>> l) {
        MoozuCashierShiftService.ShiftView v = moozuCashierShiftService.get(shiftId);
        String cur = v.shift().getCurrency();
        s.put("cashier", StrUtil.blankToDefault(v.shift().getCashierName(), String.valueOf(v.shift().getCashierUserId())));
        s.put("openedAt", local(v.shift().getOpenedAtUtc(), zone));
        s.put("closedAt", v.shift().getClosedAtUtc() == null ? "（当班）" : local(v.shift().getClosedAtUtc(), zone));
        s.put("businessDate", String.valueOf(v.shift().getBusinessDate()));
        s.put("openingFloat", MoozuReceiptTemplate.money(v.summary().openingFloat(), cur));
        s.put("expectedCash", MoozuReceiptTemplate.money(v.summary().expectedCash(), cur));
        s.put("countedCash", v.shift().getCountedCash() == null ? "" : MoozuReceiptTemplate.money(v.shift().getCountedCash(), cur));
        s.put("cashDiff", v.shift().getCashDiff() == null ? "" : MoozuReceiptTemplate.money(v.shift().getCashDiff(), cur));
        s.put("diffReason", StrUtil.nullToEmpty(v.shift().getDiffReason()));
        List<Row> methods = new ArrayList<>();
        for (MoozuCashierShiftService.MethodLine m : v.summary().methods()) {
            if (m.payCount() == 0 && m.refundCount() == 0) {
                continue;
            }
            methods.add(new Row(m.name() + " " + m.payCount() + "笔", MoozuReceiptTemplate.money(m.net(), cur)));
        }
        l.put("methods", methods);
    }

    private static String local(LocalDateTime utc, ZoneId zone) {
        return utc.atOffset(ZoneOffset.UTC).atZoneSameInstant(zone).format(TIME);
    }

    // ==================== 打印 ====================

    /** 打印：指定打印机，或本店第一台未吊销、不绑包房的打印机（优先在线）；都没有则只生成预览任务 */
    public MoozuPayPrintJobDO print(String type, Long refId, Long deviceId) {
        Rendered r = preview(type, refId);
        DeviceDO printer = pickPrinter(deviceId);
        MoozuPayPrintJobDO job = new MoozuPayPrintJobDO();
        job.setTemplateType(type);
        job.setRefId(refId);
        job.setDeviceId(printer == null ? null : printer.getId());
        job.setMsgId("print-" + IdUtil.getSnowflakeNextIdStr());
        job.setStatus(printer == null ? "PREVIEW" : "SENT");
        job.setContent(String.join("\n", r.lines()));
        job.setSendCount(printer == null ? 0 : 1);
        job.setCreatedAtUtc(moozuPayStoreContext.nowUtc());
        moozuPayPrintJobMapper.insert(job);
        if (printer != null) {
            send(printer, job, r.title());
        }
        return job;
    }

    /** 重打（同一消息 ID，打印机按 ID 幂等：已打印过的不会重复出纸） */
    public MoozuPayPrintJobDO resend(Long jobId) {
        MoozuPayPrintJobDO job = moozuPayPrintJobMapper.selectById(jobId);
        if (job == null) {
            throw exception(PRINT_JOB_NOT_EXISTS);
        }
        if (job.getDeviceId() != null && moozuPayPrintJobMapper.markResent(jobId) == 1) {
            DeviceDO printer = deviceRegistryService.validateExists(job.getDeviceId());
            send(printer, job, "重打");
        }
        return moozuPayPrintJobMapper.selectById(jobId);
    }

    public MoozuPayPrintJobDO getJob(Long jobId) {
        MoozuPayPrintJobDO job = moozuPayPrintJobMapper.selectById(jobId);
        if (job == null) {
            throw exception(PRINT_JOB_NOT_EXISTS);
        }
        return job;
    }

    private void send(DeviceDO printer, MoozuPayPrintJobDO job, String title) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("title", title);
        payload.put("lines", Arrays.asList(job.getContent().split("\n", -1)));
        payload.put("noCut", false);
        deviceUplinkService.sendEvent(printer, job.getMsgId(), "printer.print", payload);
    }

    private DeviceDO pickPrinter(Long deviceId) {
        if (deviceId != null) {
            DeviceDO d = deviceRegistryService.validateExists(deviceId);
            if (d.isRevoked() || !DeviceType.PRINTER.name().equals(d.getDeviceType())) {
                throw exception(PRINT_PRINTER_INVALID);
            }
            return d;
        }
        return deviceRegistryService.list(DeviceType.PRINTER.name(), null).stream()
                .filter(v -> DeviceDO.STATUS_ACTIVE.equals(v.status()) && v.roomId() == null)
                .sorted(Comparator.comparing((DeviceRegistryService.DeviceView v) -> !v.online()))
                .findFirst().map(v -> deviceRegistryService.validateExists(v.id())).orElse(null);
    }

    /** 打印机回报（设备上行事件，已在设备所属租户 / 门店上下文中，已按消息 ID 去重） */
    @EventListener
    public void onDeviceUplink(DeviceUplinkEvent event) {
        if (!"printer.done".equals(event.type()) || !(event.payload() instanceof Map<?, ?> p)) {
            return;
        }
        Object msgId = p.get("msgId");
        if (msgId == null) {
            return;
        }
        String status = "OK".equals(String.valueOf(p.get("status"))) ? "DONE" : "FAILED";
        int n = moozuPayPrintJobMapper.markDone(String.valueOf(msgId), status,
                StrUtil.maxLength("打印机 " + event.deviceCode() + "：" + p.get("status"), 250), moozuPayStoreContext.nowUtc());
        if (n == 0) {
            log.debug("[print] 回报的消息不是本模块的待完成任务 msgId={}", msgId);
        }
    }

    private static void validateType(String type) {
        if (!MoozuReceiptTemplate.TYPES.contains(type)) {
            throw exception(PRINT_TEMPLATE_TYPE_INVALID, type);
        }
    }

}
