package cn.iocoder.yudao.module.edge.service;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.module.clock.dal.dataobject.ClockOrderDO;
import cn.iocoder.yudao.module.clock.dal.dataobject.RotationDO;
import cn.iocoder.yudao.module.clock.dal.mysql.ClockOrderMapper;
import cn.iocoder.yudao.module.clock.service.ClockOrderService;
import cn.iocoder.yudao.module.clock.service.RotationService;
import cn.iocoder.yudao.module.edge.dal.dataobject.EdgeCommandLogDO;
import cn.iocoder.yudao.module.edge.dal.mysql.EdgeCommandLogMapper;
import cn.iocoder.yudao.module.roomsvc.dal.dataobject.SvcCallDO;
import cn.iocoder.yudao.module.roomsvc.dal.dataobject.SvcOrderDO;
import cn.iocoder.yudao.module.roomsvc.service.SvcCallService;
import cn.iocoder.yudao.module.roomsvc.service.SvcOrderService;
import cn.iocoder.yudao.module.trade.dal.dataobject.RoomSessionDO;
import cn.iocoder.yudao.module.trade.dal.mysql.RoomSessionMapper;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Component;

import java.util.Objects;
import java.util.Set;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.edge.enums.EdgeErrorCodes.*;

/**
 * 网关离线命令重放：钟房与包房服务（交易命令见 {@link EdgeSyncService}）。
 *
 * <p>调用时业务时间已固定为网关记录的发生时间（TradeClock.callAt），写入来源为 GATEWAY_OFFLINE（账单明细带来源）。
 * 幂等沿用交易的做法：命令日志按幂等键去重；业务本身也幂等（派钟 / 加钟 / 点单按幂等键，上钟 / 下钟 / 确认按状态），
 * 覆盖"业务已写、日志未写"时崩溃、以及离线期间云端已处理过同一幂等键（返回已有结果，不重复写）。
 * 状态冲突（例如离线期间云端已退钟）→ 拒绝，命令标 REJECTED 进离线日报，人工处理。
 *
 * <table>
 *   <tr><th>命令</th><th>幂等键</th><th>定位</th></tr>
 *   <tr><td>CLOCK_DISPATCH 派钟</td><td>clockRef</td><td>会话（sessionRef / sessionId）、客位、项目、网关选定的技师、派钟类型</td></tr>
 *   <tr><td>CLOCK_START 上钟</td><td>随机</td><td>钟单（clockRef / orderId）</td></tr>
 *   <tr><td>CLOCK_EXTEND 发起加钟</td><td>extensionRef</td><td>钟单、units</td></tr>
 *   <tr><td>CLOCK_CONFIRM 顾客确认加钟</td><td>随机</td><td>extensionRef（顾客凭网关本地确认码在店内确认）</td></tr>
 *   <tr><td>CLOCK_FINISH 下钟</td><td>随机</td><td>钟单；expectedAmount 核对计费金额</td></tr>
 *   <tr><td>CLOCK_WORK 排钟（上班 / 休息 / 下班）</td><td>随机</td><td>technicianId、workStatus</td></tr>
 *   <tr><td>SVC_ORDER 点单</td><td>点单幂等键</td><td>会话、lines；expectedAmount 核对总额；不再打印</td></tr>
 *   <tr><td>SVC_CALL 呼叫</td><td>callRef</td><td>会话、callType</td></tr>
 *   <tr><td>SVC_CALL_DONE 呼叫完成</td><td>随机</td><td>callRef（离线登记的）/ callId（云端已有的）</td></tr>
 * </table>
 */
@Component
public class EdgeStoreOpsReplayer {

    public static final String CLOCK_DISPATCH = "CLOCK_DISPATCH";
    public static final String CLOCK_START = "CLOCK_START";
    public static final String CLOCK_EXTEND = "CLOCK_EXTEND";
    public static final String CLOCK_CONFIRM = "CLOCK_CONFIRM";
    public static final String CLOCK_FINISH = "CLOCK_FINISH";
    public static final String CLOCK_WORK = "CLOCK_WORK";
    public static final String SVC_ORDER = "SVC_ORDER";
    public static final String SVC_CALL = "SVC_CALL";
    public static final String SVC_CALL_DONE = "SVC_CALL_DONE";

    public static final Set<String> TYPES = Set.of(CLOCK_DISPATCH, CLOCK_START, CLOCK_EXTEND, CLOCK_CONFIRM,
            CLOCK_FINISH, CLOCK_WORK, SVC_ORDER, SVC_CALL, SVC_CALL_DONE);

    private static final Set<String> CHANNELS = Set.of(SvcOrderDO.CHANNEL_STAFF, SvcOrderDO.CHANNEL_GUEST);

    /** 网关顾客断网点单的幂等键：g:<云端会话>:<客户端键>（会话凭证）或 g:L:<客户端键>（断网期间本地开台的会话） */
    static final java.util.regex.Pattern GUEST_KEY = java.util.regex.Pattern.compile("^g:(\\d{1,19}|L):[A-Za-z0-9_-]{1,40}$");

    @Resource
    private ClockOrderService clockOrderService;
    @Resource
    private RotationService rotationService;
    @Resource
    private ClockOrderMapper edgeClockOrderMapper;
    @Resource
    private SvcOrderService svcOrderService;
    @Resource
    private SvcCallService svcCallService;
    @Resource
    private RoomSessionMapper edgeRoomSessionMapper;
    @Resource
    private EdgeCommandLogMapper edgeCommandLogMapper;

    /** 白名单与必填字段（不查库） */
    static void checkWhitelist(EdgeSyncService.Command cmd) {
        switch (cmd.getType()) {
            case CLOCK_DISPATCH -> {
                if (cmd.getTechnicianId() == null || cmd.getSeatId() == null || cmd.getItemId() == null
                        || !Objects.equals(cmd.getIdempotencyKey(), cmd.getClockRef())) {
                    throw exception(COMMAND_INVALID, "派钟必须带 technicianId、seatId、itemId，且幂等键 = clockRef");
                }
                if (!ClockOrderDO.ROTATION.equals(cmd.getDispatchType()) && !ClockOrderDO.REQUESTED.equals(cmd.getDispatchType())) {
                    throw exception(COMMAND_INVALID, "派钟类型只能是 ROTATION / REQUESTED");
                }
            }
            case CLOCK_EXTEND -> {
                if (cmd.getUnits() == null || cmd.getUnits() < 1 || cmd.getUnits() > 10
                        || !Objects.equals(cmd.getIdempotencyKey(), cmd.getExtensionRef())) {
                    throw exception(COMMAND_INVALID, "加钟必须带 units（1–10），且幂等键 = extensionRef");
                }
            }
            case CLOCK_CONFIRM -> {
                if (StrUtil.isBlank(cmd.getExtensionRef())) {
                    throw exception(COMMAND_INVALID, "确认加钟必须带 extensionRef");
                }
            }
            case CLOCK_WORK -> {
                if (cmd.getTechnicianId() == null || !Set.of(RotationDO.IDLE, RotationDO.RESTING, RotationDO.OFF)
                        .contains(cmd.getWorkStatus())) {
                    throw exception(COMMAND_INVALID, "排钟必须带 technicianId 与 workStatus（IDLE / RESTING / OFF）");
                }
            }
            case SVC_ORDER -> {
                if (cmd.getLines() == null || cmd.getLines().isEmpty()) {
                    throw exception(COMMAND_INVALID, "点单必须带 lines");
                }
                // g: 前缀是顾客点单（云端顾客端 g:<会话>:<客户端键>）：网关只能用于顾客断网点单（渠道 GUEST、格式相符，G2），
                // 与在线点单同一键 → 顾客在线点单其实已成功、又经网关下单时云端按键去重；会话号在执行时再核对
                if (cmd.getIdempotencyKey().startsWith("g:") && (!SvcOrderDO.CHANNEL_GUEST.equals(cmd.getChannel())
                        || !GUEST_KEY.matcher(cmd.getIdempotencyKey()).matches())) {
                    throw exception(COMMAND_INVALID, "g: 前缀只用于顾客点单（渠道 GUEST，g:<会话|L>:<客户端键>）");
                }
                checkChannel(cmd);
            }
            case SVC_CALL -> {
                if (StrUtil.isBlank(cmd.getCallType()) || !Objects.equals(cmd.getIdempotencyKey(), cmd.getCallRef())) {
                    throw exception(COMMAND_INVALID, "呼叫必须带 callType，且幂等键 = callRef");
                }
                checkChannel(cmd);
            }
            case CLOCK_START, CLOCK_FINISH, SVC_CALL_DONE -> {
                // 定位字段在执行时校验
            }
            default -> throw exception(OFFLINE_COMMAND_NOT_ALLOWED, cmd.getType());
        }
    }

    private static void checkChannel(EdgeSyncService.Command cmd) {
        if (cmd.getChannel() != null && !CHANNELS.contains(cmd.getChannel())) {
            throw exception(COMMAND_INVALID, "渠道只能是 STAFF / GUEST");
        }
    }

    /** 执行（已在业务时间与来源上下文中）；不是本类的命令返回 false */
    boolean execute(EdgeSyncService.Command cmd, EdgeSyncService.CommandResult result) {
        if (!TYPES.contains(cmd.getType())) {
            return false;
        }
        checkWhitelist(cmd);
        switch (cmd.getType()) {
            case CLOCK_DISPATCH -> {
                ClockOrderDO order = clockOrderService.dispatchReplayed(resolveSession(cmd), cmd.getSeatId(),
                        cmd.getItemId(), cmd.getTechnicianId(), ClockOrderDO.ROTATION.equals(cmd.getDispatchType()),
                        cmd.getClockRef(), EdgeOperatorContext.currentOperatorId());
                if (!Objects.equals(order.getTechnicianId(), cmd.getTechnicianId())) {
                    // 同一幂等键云端已派给了别的技师（离线前在线派过）：以云端为准，标记不一致
                    result.setAmountMismatch(true);
                    result.setMsg("云端钟单技师 " + order.getTechnicianId() + " 与网关 " + cmd.getTechnicianId() + " 不一致");
                }
                result.setCloudId(order.getId());
            }
            case CLOCK_START -> result.setCloudId(clockOrderService.start(resolveOrder(cmd), null).getId());
            case CLOCK_EXTEND -> {
                ClockOrderService.ExtensionRequest r = clockOrderService.requestExtension(resolveOrder(cmd),
                        cmd.getUnits(), cmd.getExtensionRef(), EdgeOperatorContext.currentOperatorId(), null);
                result.setCloudId(r.getExtension().getId());
            }
            case CLOCK_CONFIRM -> result.setCloudId(clockOrderService.confirmReplayed(cmd.getExtensionRef()).extensionId());
            case CLOCK_FINISH -> {
                ClockOrderDO order = clockOrderService.finish(resolveOrder(cmd), EdgeOperatorContext.currentOperatorId(), null);
                result.setCloudId(order.getId());
                result.setAmountDue(order.getBillAmount());
                checkAmount(cmd, result, order.getBillAmount(), "下钟计费");
            }
            case CLOCK_WORK -> result.setCloudId(rotationService.setWorkStatus(cmd.getTechnicianId(), cmd.getWorkStatus()).getId());
            case SVC_ORDER -> {
                Long svcSession = resolveSession(cmd);
                String key = cmd.getIdempotencyKey();
                if (key.startsWith("g:") && !key.startsWith("g:L:") && !key.startsWith("g:" + svcSession + ":")) {
                    throw exception(COMMAND_INVALID, "顾客点单幂等键里的会话与命令的会话不一致");
                }
                SvcOrderService.OrderView view = svcOrderService.placeReplayed(svcSession,
                        cmd.getLines().stream().map(l -> new SvcOrderService.LineInput(l.getSkuId(), l.getQuantity())).toList(),
                        cmd.getRemark(), StrUtil.blankToDefault(cmd.getChannel(), SvcOrderDO.CHANNEL_STAFF),
                        cmd.getIdempotencyKey(), EdgeOperatorContext.currentOperatorId());
                result.setCloudId(view.getOrder().getId());
                result.setAmountDue(view.getOrder().getTotalAmount());
                checkAmount(cmd, result, view.getOrder().getTotalAmount(), "点单总额");
            }
            case SVC_CALL -> {
                SvcCallDO call = svcCallService.create(resolveSession(cmd), cmd.getCallType(), cmd.getNote(),
                        StrUtil.blankToDefault(cmd.getChannel(), SvcOrderDO.CHANNEL_STAFF));
                result.setCloudId(call.getId());
            }
            case SVC_CALL_DONE -> result.setCloudId(svcCallService.done(resolveCall(cmd), EdgeOperatorContext.currentOperatorId()).getId());
            default -> {
                return false;
            }
        }
        return true;
    }

    private static void checkAmount(EdgeSyncService.Command cmd, EdgeSyncService.CommandResult result, Long cloud, String what) {
        if (cmd.getExpectedAmount() != null && !cmd.getExpectedAmount().equals(cloud)) {
            result.setAmountMismatch(true);
            result.setMsg("云端" + what + " " + cloud + " 与网关 " + cmd.getExpectedAmount() + " 不一致");
        }
    }

    /** 会话：网关会话引用（= 开台幂等键）优先，否则云端会话编号 */
    private Long resolveSession(EdgeSyncService.Command cmd) {
        if (StrUtil.isNotBlank(cmd.getSessionRef())) {
            RoomSessionDO session = edgeRoomSessionMapper.selectByIdempotencyKey(cmd.getSessionRef());
            if (session == null) {
                throw exception(SESSION_REF_NOT_FOUND, cmd.getSessionRef());
            }
            return session.getId();
        }
        if (cmd.getSessionId() != null && edgeRoomSessionMapper.selectById(cmd.getSessionId()) != null) {
            return cmd.getSessionId();
        }
        throw exception(SESSION_REF_NOT_FOUND, String.valueOf(cmd.getSessionId()));
    }

    /** 钟单：网关钟单引用（= 派钟幂等键，在线 / 离线派的都能解析）优先，否则云端钟单编号 */
    private Long resolveOrder(EdgeSyncService.Command cmd) {
        if (StrUtil.isNotBlank(cmd.getClockRef())) {
            ClockOrderDO order = edgeClockOrderMapper.selectByIdempotencyKey(cmd.getClockRef());
            if (order == null) {
                throw exception(SESSION_REF_NOT_FOUND, "钟单 " + cmd.getClockRef());
            }
            return order.getId();
        }
        if (cmd.getOrderId() != null) {
            return cmd.getOrderId();
        }
        throw exception(COMMAND_INVALID, "钟单命令必须带 clockRef 或 orderId");
    }

    /** 呼叫：离线登记的按呼叫命令的结果找云端编号，否则云端呼叫编号 */
    private Long resolveCall(EdgeSyncService.Command cmd) {
        if (StrUtil.isNotBlank(cmd.getCallRef())) {
            EdgeCommandLogDO created = edgeCommandLogMapper.selectByIdempotencyKey(cmd.getCallRef());
            if (created == null || created.getCloudId() == null) {
                throw exception(SESSION_REF_NOT_FOUND, "呼叫 " + cmd.getCallRef());
            }
            return created.getCloudId();
        }
        if (cmd.getCallId() != null) {
            return cmd.getCallId();
        }
        throw exception(COMMAND_INVALID, "呼叫完成必须带 callRef 或 callId");
    }

}
