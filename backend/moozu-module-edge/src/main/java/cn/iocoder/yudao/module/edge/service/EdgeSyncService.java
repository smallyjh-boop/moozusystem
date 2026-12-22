package cn.iocoder.yudao.module.edge.service;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.module.edge.dal.dataobject.EdgeCommandLogDO;
import cn.iocoder.yudao.module.edge.dal.dataobject.EdgeSyncBatchDO;
import cn.iocoder.yudao.module.edge.dal.mysql.EdgeCommandLogMapper;
import cn.iocoder.yudao.module.edge.dal.mysql.EdgeSyncBatchMapper;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import cn.iocoder.yudao.module.store.dal.mysql.StoreMapper;
import cn.iocoder.yudao.module.store.service.store.BusinessDayUtils;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillItemDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillPaymentDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.RoomSessionDO;
import cn.iocoder.yudao.module.trade.dal.mysql.BillItemMapper;
import cn.iocoder.yudao.module.trade.dal.mysql.BillPaymentMapper;
import cn.iocoder.yudao.module.trade.dal.mysql.RoomSessionMapper;
import cn.iocoder.yudao.module.trade.service.TradeClock;
import cn.iocoder.yudao.module.trade.service.TradeOrigin;
import cn.iocoder.yudao.module.trade.service.bill.BillService;
import cn.iocoder.yudao.module.trade.service.session.RoomSessionService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDate;
import java.util.*;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.edge.enums.EdgeErrorCodes.*;

/**
 * 网关离线命令重放：命令日志 + 幂等键，按网关序号顺序执行，不做行级合并。
 *
 * <ul>
 *   <li>整批先做 fencing 校验（网关、令牌、未过期），每条命令执行前再校验一次；中途失去租约则后续命令标为 NOT_PROCESSED</li>
 *   <li>幂等：命令日志按幂等键唯一，已处理的命令直接返回首次结果（duplicate = true）；交易服务自身也按幂等键去重，
 *       覆盖"业务已写入、日志未写入"时崩溃的情况</li>
 *   <li>离线白名单：开台、加单（酒水 / 服务）、结账、现金收款；钟房与包房服务见 {@link EdgeStoreOpsReplayer}；
 *       储值、券、冲销、转房并房、退钟等一律拒绝</li>
 *   <li>业务时间：用网关估算的发生时间重放（{@link TradeClock#callAt}），营业日、房费与网关本地一致</li>
 *   <li>写入来源：离线命令标记 GATEWAY_OFFLINE，进防飞单日报</li>
 * </ul>
 */
@Service
@Slf4j
public class EdgeSyncService {

    public static final String OPEN = "OPEN";
    public static final String ADD_ITEM = "ADD_ITEM";
    public static final String SETTLE = "SETTLE";
    public static final String PAY = "PAY";
    private static final Set<String> OFFLINE_ITEM_TYPES = Set.of(BillService.TYPE_PRODUCT, BillService.TYPE_SERVICE);

    public static final String STATUS_OK = "OK";
    public static final String STATUS_REJECTED = "REJECTED";
    public static final String STATUS_NOT_PROCESSED = "NOT_PROCESSED";

    /** 网关时间最多允许比云端快多少（毫秒），超出按云端当前时间记 */
    private static final long MAX_FUTURE_SKEW_MS = 5_000;

    @Resource
    private StoreLeaseService leaseService;
    @Resource
    private EdgeCommandLogMapper logMapper;
    @Resource
    private EdgeSyncBatchMapper batchMapper;
    @Resource
    private RoomSessionService sessionService;
    @Resource
    private BillService billService;
    @Resource
    private RoomSessionMapper sessionMapper;
    @Resource
    private BillItemMapper itemMapper;
    @Resource
    private BillPaymentMapper paymentMapper;
    @Resource
    private StoreMapper storeMapper;
    @Resource
    private TradeClock clock;
    @Resource
    private EdgeStoreOpsReplayer storeOpsReplayer;
    @Resource
    private EdgeOperatorContext edgeOperatorContext;

    @Data
    public static class Command {
        @NotNull @Positive private Long seq;
        @NotBlank private String type;
        @NotBlank @Size(max = 64) private String idempotencyKey;
        /** 网关本地会话编号（UUIDv7）= 开台命令的幂等键；排钟（上下班）等与会话无关的命令为空 */
        @Size(max = 64) private String sessionRef;
        /** 云端会话编号：会话不是经本网关开台的（网关只知道云端编号）时用，sessionRef 为空才看 */
        private Long sessionId;
        private boolean offline = true;
        /** 网关单调时钟读数（毫秒） */
        private Long monoMs;
        /** 业务发生时间（毫秒）：网关按"云端锚点时间 + 单调时钟偏移"估算 */
        @NotNull private Long occurredAtMs;
        // OPEN
        private Long roomId;
        private Integer guestCount;
        // ADD_ITEM
        private String itemType;
        private String name;
        private Integer quantity;
        private Long unitPrice;
        // SETTLE：网关本地算出的应收，用于核对
        private Long expectedAmountDue;
        // PAY
        private String method;
        private Long amount;
        // ---------- 钟房（见 EdgeStoreOpsReplayer） ----------
        /** 网关本地钟单编号 = 派钟幂等键；在线派的钟也用它定位云端钟单 */
        @Size(max = 64) private String clockRef;
        /** 云端钟单编号（钟单不是经本网关派的时用；clockRef 为空才看） */
        private Long orderId;
        private Long seatId;
        private Long itemId;
        private Long technicianId;
        /** ROTATION 轮钟（网关按本地队列选的技师）/ REQUESTED 点钟 */
        private String dispatchType;
        private Integer units;
        /** 加钟请求编号 = 加钟请求幂等键（确认命令用它定位） */
        @Size(max = 64) private String extensionRef;
        /** 排钟：IDLE 上班 / RESTING 休息 / OFF 下班 */
        private String workStatus;
        /** 下钟 / 点单：网关本地算出的金额，用于核对 */
        private Long expectedAmount;
        // ---------- 包房服务 ----------
        @Size(max = 50) private List<@Valid Line> lines;
        @Size(max = 255) private String remark;
        /** 点单 / 呼叫渠道：STAFF 员工 / GUEST 顾客在店内扫码（经网关） */
        private String channel;
        private String callType;
        @Size(max = 200) private String note;
        /** 网关本地呼叫编号 = 呼叫命令幂等键 */
        @Size(max = 64) private String callRef;
        /** 云端呼叫编号（呼叫不是经本网关离线登记的时用） */
        private Long callId;
        // ---------- 操作人（员工断网页，凭员工断网凭证认人，H2） ----------
        /** 操作员工编号；空 = 不知道是谁（老接口 / 顾客操作），按网关登录令牌的身份写入 */
        private Long operatorUserId;
        @Size(max = 64) private String operatorName;
    }

    @Data
    public static class Line {
        @NotNull private Long skuId;
        @Min(1) private int quantity = 1;
    }

    @Data
    public static class UploadReq {
        @NotBlank @Size(max = 64) private String batchId;
        @NotEmpty @Size(max = 500) private List<@Valid Command> commands;
    }

    @Data
    public static class CommandResult {
        private long seq;
        private String type;
        private String idempotencyKey;
        private String status;
        private boolean duplicate;
        private int code;
        private String msg;
        private Long cloudId;
        private Long amountDue;
        private boolean amountMismatch;
    }

    @Data
    public static class UploadResp {
        private String batchId;
        private long leaseToken;
        private List<CommandResult> results = new ArrayList<>();
    }

    public UploadResp upload(String gatewayId, Long token, UploadReq req) {
        leaseService.checkGatewayToken(gatewayId, token);
        List<Command> commands = new ArrayList<>(req.getCommands());
        commands.sort(Comparator.comparing(Command::getSeq));
        StoreDO store = storeMapper.selectById(StoreContextHolder.getRequiredStoreId());
        UploadResp resp = new UploadResp();
        resp.setBatchId(req.getBatchId());
        resp.setLeaseToken(token);
        boolean leaseLost = false;
        for (Command cmd : commands) {
            EdgeCommandLogDO done = logMapper.selectByIdempotencyKey(cmd.getIdempotencyKey());
            if (done != null) {
                resp.getResults().add(fromLog(done, true));
                continue;
            }
            if (!leaseLost) {
                try {
                    leaseService.checkGatewayToken(gatewayId, token);
                } catch (ServiceException e) {
                    leaseLost = true;
                }
            }
            if (leaseLost) {
                CommandResult r = baseResult(cmd);
                r.setStatus(STATUS_NOT_PROCESSED);
                r.setCode(LEASE_TOKEN_STALE.getCode());
                r.setMsg(LEASE_TOKEN_STALE.getMsg());
                resp.getResults().add(r);
                continue;
            }
            resp.getResults().add(executeAndLog(gatewayId, token, req.getBatchId(), store, cmd));
        }
        saveBatch(gatewayId, token, req.getBatchId(), commands, resp.getResults());
        return resp;
    }

    // ==================== 执行 ====================

    private CommandResult executeAndLog(String gatewayId, Long token, String batchId, StoreDO store, Command cmd) {
        Instant now = Instant.now();
        Instant occurredAt = Instant.ofEpochMilli(cmd.getOccurredAtMs());
        if (occurredAt.isAfter(now.plusMillis(MAX_FUTURE_SKEW_MS))) {
            occurredAt = now;
        }
        CommandResult result = baseResult(cmd);
        Instant at = occurredAt;
        TradeOrigin.set(cmd.isOffline() ? TradeOrigin.GATEWAY_OFFLINE : TradeOrigin.GATEWAY);
        try {
            clock.callAt(at, () -> edgeOperatorContext.callAs(cmd.getOperatorUserId(), () -> {
                execute(cmd, result);
                return null;
            }));
            result.setStatus(STATUS_OK);
        } catch (ServiceException e) {
            result.setStatus(STATUS_REJECTED);
            result.setCode(e.getCode());
            result.setMsg(e.getMessage());
        } finally {
            TradeOrigin.clear();
        }

        EdgeCommandLogDO entry = new EdgeCommandLogDO();
        entry.setGatewayId(gatewayId);
        entry.setBatchId(batchId);
        entry.setLeaseEpoch(token);
        entry.setSeq(cmd.getSeq());
        entry.setCommandType(cmd.getType());
        entry.setIdempotencyKey(cmd.getIdempotencyKey());
        entry.setSessionRef(cmd.getSessionRef());
        entry.setOffline(cmd.isOffline());
        entry.setGatewayMonoMs(cmd.getMonoMs());
        entry.setOccurredAtUtc(BusinessDayUtils.utc(at));
        entry.setBusinessDate(BusinessDayUtils.businessDate(store, at));
        entry.setPayload(abbreviate(JsonUtils.toJsonString(cmd), 2000));
        entry.setStatus(result.getStatus());
        entry.setResultCode(result.getCode());
        entry.setResultMsg(abbreviate(result.getMsg(), 512));
        entry.setCloudId(result.getCloudId());
        entry.setAmountMismatch(result.isAmountMismatch());
        entry.setResultJson(abbreviate(JsonUtils.toJsonString(result), 1000));
        entry.setCreatedAtUtc(BusinessDayUtils.utc(now));
        entry.setOperatorUserId(cmd.getOperatorUserId());
        entry.setOperatorName(cmd.getOperatorName());
        try {
            logMapper.insert(entry);
        } catch (DuplicateKeyException e) {
            // 同一命令被并发重放：以先写入的结果为准
            return fromLog(logMapper.selectByIdempotencyKey(cmd.getIdempotencyKey()), true);
        }
        return result;
    }

    private void execute(Command cmd, CommandResult result) {
        checkWhitelist(cmd);
        switch (cmd.getType()) {
            case OPEN -> {
                if (cmd.getRoomId() == null || !cmd.getIdempotencyKey().equals(cmd.getSessionRef())) {
                    throw exception(COMMAND_INVALID, "开台必须带 roomId，且幂等键 = sessionRef");
                }
                int guests = cmd.getGuestCount() == null ? 1 : cmd.getGuestCount();
                result.setCloudId(sessionService.open(cmd.getRoomId(), guests, cmd.getSessionRef()));
            }
            case ADD_ITEM -> {
                Long sessionId = resolveSession(cmd.getSessionRef());
                if (cmd.getName() == null || cmd.getUnitPrice() == null) {
                    throw exception(COMMAND_INVALID, "加单必须带 name、unitPrice");
                }
                int qty = cmd.getQuantity() == null ? 1 : cmd.getQuantity();
                BillItemDO item = billService.addItem(sessionId, cmd.getItemType(), cmd.getName(), qty,
                        cmd.getUnitPrice(), cmd.getIdempotencyKey());
                result.setCloudId(item.getId());
            }
            case SETTLE -> {
                Long sessionId = resolveSession(cmd.getSessionRef());
                BillDO bill = billService.getBillBySession(sessionId);
                if (bill != null && !RoomSessionService.OPEN.equals(bill.getStatus())
                        && !RoomSessionService.MERGED.equals(bill.getStatus())) {
                    // 已结账（业务已执行但命令日志未写入时崩溃）：按幂等处理，返回当前应收
                    result.setCloudId(bill.getId());
                } else {
                    bill = billService.startSettle(sessionId);
                    result.setCloudId(bill.getId());
                }
                result.setAmountDue(bill.getAmountDue());
                if (cmd.getExpectedAmountDue() != null && !cmd.getExpectedAmountDue().equals(bill.getAmountDue())) {
                    result.setAmountMismatch(true);
                    result.setMsg("云端应收 " + bill.getAmountDue() + " 与网关应收 " + cmd.getExpectedAmountDue() + " 不一致");
                }
            }
            case PAY -> {
                Long sessionId = resolveSession(cmd.getSessionRef());
                BillDO bill = billService.getBillBySession(sessionId);
                if (cmd.getAmount() == null) {
                    throw exception(COMMAND_INVALID, "收款必须带 amount");
                }
                BillPaymentDO payment = billService.pay(bill.getId(), cmd.getMethod(), cmd.getAmount(), null,
                        cmd.getIdempotencyKey());
                result.setCloudId(payment.getId());
            }
            default -> {
                if (!storeOpsReplayer.execute(cmd, result)) {
                    throw exception(COMMAND_INVALID, "未知命令类型 " + cmd.getType());
                }
            }
        }
    }

    /**
     * 离线白名单：开台、加单（酒水 / 服务）、结账、现金收款；钟房派钟 / 上钟 / 加钟（发起、顾客确认）/ 下钟 / 排钟；
     * 包房服务点单、呼叫、呼叫完成。退钟、储值、券、冲销、转房并房等一律拒绝。
     */
    static void checkWhitelist(Command cmd) {
        String type = cmd.getType();
        if (EdgeStoreOpsReplayer.TYPES.contains(type)) {
            EdgeStoreOpsReplayer.checkWhitelist(cmd);
            return;
        }
        if (!Set.of(OPEN, ADD_ITEM, SETTLE, PAY).contains(type)) {
            throw exception(OFFLINE_COMMAND_NOT_ALLOWED, type);
        }
        if (ADD_ITEM.equals(type) && !OFFLINE_ITEM_TYPES.contains(cmd.getItemType())) {
            throw exception(OFFLINE_COMMAND_NOT_ALLOWED, "加单类型 " + cmd.getItemType());
        }
        if (PAY.equals(type) && !BillService.PAY_CASH.equals(cmd.getMethod())) {
            throw exception(OFFLINE_COMMAND_NOT_ALLOWED, "支付方式 " + cmd.getMethod() + "（离线只允许现金）");
        }
    }

    /** 网关会话引用 = 开台幂等键：在线开台（转发）与离线开台（重放）都能解析 */
    private Long resolveSession(String sessionRef) {
        RoomSessionDO session = sessionRef == null ? null : sessionMapper.selectByIdempotencyKey(sessionRef);
        if (session == null) {
            throw exception(SESSION_REF_NOT_FOUND, sessionRef);
        }
        return session.getId();
    }

    // ==================== 日报 ====================

    @Data
    public static class OfflineReport {
        private LocalDate businessDate;
        private int commandCount;
        private int okCount;
        private int rejectedCount;
        private int amountMismatchCount;
        /** 云端交易数据中按写入来源统计：会话、明细、支付 */
        private Map<String, Map<String, Long>> originCounts = new LinkedHashMap<>();
        private long offlineCashAmount;
        private List<EdgeCommandLogDO> commands;
    }

    /** 防飞单日报（离线部分）：网关离线期间的全部命令及其结果、云端交易数据的来源分布 */
    public OfflineReport offlineReport(LocalDate businessDate) {
        OfflineReport report = new OfflineReport();
        report.setBusinessDate(businessDate);
        List<EdgeCommandLogDO> logs = logMapper.selectListByBusinessDate(businessDate);
        report.setCommands(logs);
        report.setCommandCount(logs.size());
        report.setOkCount((int) logs.stream().filter(l -> STATUS_OK.equals(l.getStatus())).count());
        report.setRejectedCount((int) logs.stream().filter(l -> STATUS_REJECTED.equals(l.getStatus())).count());
        report.setAmountMismatchCount((int) logs.stream().filter(l -> Boolean.TRUE.equals(l.getAmountMismatch())).count());
        for (String origin : List.of(TradeOrigin.CLOUD, TradeOrigin.GATEWAY, TradeOrigin.GATEWAY_OFFLINE)) {
            Map<String, Long> counts = new LinkedHashMap<>();
            counts.put("sessions", sessionMapper.selectCount(new LambdaQueryWrapper<RoomSessionDO>()
                    .eq(RoomSessionDO::getBusinessDate, businessDate).eq(RoomSessionDO::getOrigin, origin)));
            counts.put("items", itemMapper.selectCount(new LambdaQueryWrapper<BillItemDO>()
                    .eq(BillItemDO::getBusinessDate, businessDate).eq(BillItemDO::getOrigin, origin)));
            counts.put("payments", paymentMapper.selectCount(new LambdaQueryWrapper<BillPaymentDO>()
                    .eq(BillPaymentDO::getBusinessDate, businessDate).eq(BillPaymentDO::getOrigin, origin)));
            report.getOriginCounts().put(origin, counts);
        }
        report.setOfflineCashAmount(paymentMapper.selectList(new LambdaQueryWrapper<BillPaymentDO>()
                        .eq(BillPaymentDO::getBusinessDate, businessDate)
                        .eq(BillPaymentDO::getOrigin, TradeOrigin.GATEWAY_OFFLINE)).stream()
                .mapToLong(BillPaymentDO::getAmount).sum());
        return report;
    }

    // ==================== 内部 ====================

    private static CommandResult baseResult(Command cmd) {
        CommandResult r = new CommandResult();
        r.setSeq(cmd.getSeq());
        r.setType(cmd.getType());
        r.setIdempotencyKey(cmd.getIdempotencyKey());
        return r;
    }

    private static CommandResult fromLog(EdgeCommandLogDO log, boolean duplicate) {
        CommandResult r = JsonUtils.parseObject(log.getResultJson(), CommandResult.class);
        if (r == null) {
            r = new CommandResult();
            r.setSeq(log.getSeq());
            r.setType(log.getCommandType());
            r.setIdempotencyKey(log.getIdempotencyKey());
            r.setStatus(log.getStatus());
            r.setCode(log.getResultCode());
            r.setMsg(log.getResultMsg());
            r.setCloudId(log.getCloudId());
        }
        r.setDuplicate(duplicate);
        return r;
    }

    private void saveBatch(String gatewayId, Long token, String batchId, List<Command> commands,
                           List<CommandResult> results) {
        EdgeSyncBatchDO batch = new EdgeSyncBatchDO();
        batch.setGatewayId(gatewayId);
        batch.setBatchId(batchId);
        batch.setLeaseEpoch(token);
        batch.setCommandCount(commands.size());
        batch.setOkCount((int) results.stream().filter(r -> !r.isDuplicate() && STATUS_OK.equals(r.getStatus())).count());
        batch.setRejectedCount((int) results.stream().filter(r -> !r.isDuplicate() && STATUS_REJECTED.equals(r.getStatus())).count());
        batch.setDuplicateCount((int) results.stream().filter(CommandResult::isDuplicate).count());
        batch.setNotProcessedCount((int) results.stream().filter(r -> STATUS_NOT_PROCESSED.equals(r.getStatus())).count());
        batch.setFirstSeq(commands.isEmpty() ? null : commands.get(0).getSeq());
        batch.setLastSeq(commands.isEmpty() ? null : commands.get(commands.size() - 1).getSeq());
        batch.setCreatedAtUtc(BusinessDayUtils.utc(Instant.now()));
        batchMapper.insert(batch);
    }

    private static String abbreviate(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }

}
