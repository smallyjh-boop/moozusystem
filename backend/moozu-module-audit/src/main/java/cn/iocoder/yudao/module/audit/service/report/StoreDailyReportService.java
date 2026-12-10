package cn.iocoder.yudao.module.audit.service.report;

import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.audit.dal.dataobject.StoreDailyDimDO;
import cn.iocoder.yudao.module.audit.dal.dataobject.StoreDailyReportDO;
import cn.iocoder.yudao.module.audit.dal.mysql.AnomalyEventMapper;
import cn.iocoder.yudao.module.audit.dal.mysql.SensitiveOpLogMapper;
import cn.iocoder.yudao.module.audit.dal.mysql.StoreDailyDimMapper;
import cn.iocoder.yudao.module.audit.dal.mysql.StoreDailyReportMapper;
import cn.iocoder.yudao.module.audit.framework.AuditConfigKeys;
import cn.iocoder.yudao.module.audit.service.AuditClock;
import cn.iocoder.yudao.module.clock.dal.dataobject.ClockOrderDO;
import cn.iocoder.yudao.module.clock.dal.dataobject.TechnicianDO;
import cn.iocoder.yudao.module.clock.dal.mysql.ClockCommissionMapper;
import cn.iocoder.yudao.module.clock.dal.mysql.ClockOrderMapper;
import cn.iocoder.yudao.module.clock.dal.mysql.TechnicianMapper;
import cn.iocoder.yudao.module.karaoke.dal.dataobject.KaraokePlayRecordDO;
import cn.iocoder.yudao.module.karaoke.dal.mysql.KaraokePlayRecordMapper;
import cn.iocoder.yudao.module.member.dal.dataobject.BrandMemberDO;
import cn.iocoder.yudao.module.member.dal.mysql.BrandMemberMapper;
import cn.iocoder.yudao.module.store.dal.dataobject.RoomDO;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import cn.iocoder.yudao.module.store.dal.mysql.RoomMapper;
import cn.iocoder.yudao.module.store.service.config.MoozuConfigService;
import cn.iocoder.yudao.module.trade.dal.dataobject.*;
import cn.iocoder.yudao.module.trade.dal.mysql.*;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.audit.enums.AuditErrorCodes.REPORT_DAY_NOT_ENDED;

/**
 * 门店营业日报（门店级）：营业日结束后从交易 / 钟房 / 会员 / 点歌 / 防飞单表按营业日取数，算好写入汇总表；
 * 查询只读汇总表，不实时扫大表。重跑幂等：汇总行覆盖（generation + 1），维度行整日删除重建，同一事务。
 */
@Service
public class StoreDailyReportService {

    @Resource
    private StoreDailyReportMapper storeDailyReportMapper;
    @Resource
    private StoreDailyDimMapper storeDailyDimMapper;
    @Resource
    private AnomalyEventMapper anomalyEventMapper;
    @Resource
    private SensitiveOpLogMapper sensitiveOpLogMapper;
    @Resource
    private AuditClock auditClock;
    @Resource
    private TransactionTemplate transactionTemplate;
    @Resource
    private BillMapper auditBillMapper;
    @Resource
    private BillItemMapper auditBillItemMapper;
    @Resource
    private BillPaymentMapper auditBillPaymentMapper;
    @Resource
    private RoomSessionMapper auditSessionMapper;
    @Resource
    private RoomOccupancyMapper auditOccupancyMapper;
    @Resource
    private SessionCancelAuditMapper auditCancelAuditMapper;
    @Resource
    private RoomMapper auditRoomMapper;
    @Resource
    private ClockOrderMapper auditClockOrderMapper;
    @Resource
    private ClockCommissionMapper auditCommissionMapper;
    @Resource
    private TechnicianMapper auditTechnicianMapper;
    @Resource
    private BrandMemberMapper auditMemberMapper;
    @Resource
    private KaraokePlayRecordMapper auditPlayRecordMapper;
    @Resource
    private MoozuConfigService auditMoozuConfigService;

    /** 营业日是否已结束（当前时间 ≥ 窗口结束 + 延迟分钟） */
    public boolean dayEnded(StoreDO store, LocalDate businessDate, int delayMinutes) {
        return !auditClock.nowUtc().isBefore(AuditClock.window(store, businessDate).endUtc().plusMinutes(delayMinutes));
    }

    /** 生成（或重跑）本店某营业日的日报。营业日未结束时拒绝 */
    public StoreDailyReportDO generate(LocalDate businessDate) {
        StoreDO store = auditClock.store();
        if (!dayEnded(store, businessDate, 0)) {
            throw exception(REPORT_DAY_NOT_ENDED, businessDate);
        }
        DailyReportCalculator.Output out = DailyReportCalculator.calculate(load(store, businessDate));
        return transactionTemplate.execute(status -> {
            StoreDailyReportDO report = out.report();
            report.setGeneratedAtUtc(auditClock.nowUtc());
            StoreDailyReportDO existing = storeDailyReportMapper.selectByBusinessDate(businessDate);
            if (existing != null) {
                report.setId(existing.getId());
                report.setGeneration(existing.getGeneration() + 1);
                storeDailyReportMapper.updateById(report);
            } else {
                report.setGeneration(1);
                storeDailyReportMapper.insert(report);
            }
            storeDailyDimMapper.deleteByBusinessDate(businessDate);
            if (!out.dims().isEmpty()) {
                storeDailyDimMapper.insertBatch(out.dims());
            }
            return storeDailyReportMapper.selectById(report.getId());
        });
    }

    DailyReportCalculator.Input load(StoreDO store, LocalDate businessDate) {
        AuditClock.DayWindow window = AuditClock.window(store, businessDate);
        DailyReportCalculator.Input in = new DailyReportCalculator.Input();
        in.setBusinessDate(businessDate);
        in.setCurrency(store.getCurrency());
        in.setDayStartUtc(window.startUtc());
        in.setDayEndUtc(window.endUtc());
        in.setNowUtc(auditClock.nowUtc());

        List<BillDO> bills = auditBillMapper.selectListByBusinessDate(businessDate);
        in.setBills(bills);
        List<RoomSessionDO> sessions = auditSessionMapper.selectList(RoomSessionDO::getBusinessDate, businessDate);
        in.setSessions(sessions);
        List<BillDO> paid = bills.stream().filter(b -> "PAID".equals(b.getStatus())).toList();
        List<Long> paidSessionIds = paid.stream().map(BillDO::getSessionId).toList();
        List<RoomSessionDO> merged = paidSessionIds.isEmpty() ? List.of()
                : auditSessionMapper.selectList(new LambdaQueryWrapperX<RoomSessionDO>()
                .in(RoomSessionDO::getMergedIntoSessionId, paidSessionIds));
        in.setMergedSessions(merged);
        List<Long> itemBillIds = new ArrayList<>(paid.stream().map(BillDO::getId).toList());
        if (!merged.isEmpty()) {
            auditBillMapper.selectList(new LambdaQueryWrapperX<BillDO>()
                            .in(BillDO::getSessionId, merged.stream().map(RoomSessionDO::getId).toList()))
                    .forEach(b -> itemBillIds.add(b.getId()));
        }
        in.setItems(itemBillIds.isEmpty() ? List.of() : auditBillItemMapper.selectListByBillIds(itemBillIds));
        in.setPayments(paid.isEmpty() ? List.of() : auditBillPaymentMapper.selectList(new LambdaQueryWrapperX<BillPaymentDO>()
                .in(BillPaymentDO::getBillId, paid.stream().map(BillDO::getId).toList())));
        // 已结账退款（第 32 条）：ORIGINAL_DAY 取本营业日结清账单的退款；REFUND_DAY / NONE 取本营业日窗口内发生的退款
        AuditConfigKeys.RefundRevenueMode refundMode = auditMoozuConfigService.getEnum(AuditConfigKeys.REPORT_REFUND_MODE,
                AuditConfigKeys.RefundRevenueMode.class);
        in.setRefundMode(refundMode);
        if (refundMode == AuditConfigKeys.RefundRevenueMode.ORIGINAL_DAY) {
            in.setRefunds(in.getPayments().stream().filter(p -> p.getAmount() != null && p.getAmount() < 0).toList());
        } else {
            in.setRefunds(auditBillPaymentMapper.selectList(new LambdaQueryWrapperX<BillPaymentDO>()
                    .lt(BillPaymentDO::getAmount, 0)
                    .ge(BillPaymentDO::getPaidAtUtc, window.startUtc())
                    .lt(BillPaymentDO::getPaidAtUtc, window.endUtc())));
        }
        in.setBillSegments(paidSessionIds.isEmpty() ? List.of() : auditOccupancyMapper.selectListBySessions(paidSessionIds));
        in.setWindowSegments(auditOccupancyMapper.selectList(new LambdaQueryWrapperX<RoomOccupancyDO>()
                .lt(RoomOccupancyDO::getStartAtUtc, window.endUtc())
                .and(w -> w.isNull(RoomOccupancyDO::getEndAtUtc).or().gt(RoomOccupancyDO::getEndAtUtc, window.startUtc()))));
        Map<Long, String> rooms = new TreeMap<>();
        for (RoomDO room : auditRoomMapper.selectList()) {
            if (room.getStatus() == null || room.getStatus() == 0) {
                rooms.put(room.getId(), room.getRoomNo() != null ? room.getRoomNo() : room.getName());
            }
        }
        in.setRooms(rooms);

        List<ClockOrderDO> orders = auditClockOrderMapper.selectList(new LambdaQueryWrapperX<ClockOrderDO>()
                .eq(ClockOrderDO::getBusinessDate, businessDate).eq(ClockOrderDO::getStatus, ClockOrderDO.FINISHED));
        in.setClockOrders(orders);
        in.setCommissions(auditCommissionMapper.selectListByBusinessDate(businessDate));
        Set<Long> techIds = new HashSet<>();
        orders.forEach(o -> techIds.add(o.getTechnicianId()));
        in.getCommissions().forEach(c -> techIds.add(c.getTechnicianId()));
        Map<Long, String> techNames = new HashMap<>();
        if (!techIds.isEmpty()) {
            for (TechnicianDO t : auditTechnicianMapper.selectByIds(techIds)) {
                techNames.put(t.getId(), t.getTechNo() + " " + t.getName());
            }
        }
        in.setTechnicianNames(techNames);

        Set<Long> memberIds = new HashSet<>();
        sessions.forEach(s -> {
            if (s.getMemberId() != null) {
                memberIds.add(s.getMemberId());
            }
        });
        Map<Long, String> levels = new HashMap<>();
        if (!memberIds.isEmpty()) {
            for (BrandMemberDO m : auditMemberMapper.selectByIds(memberIds)) {
                levels.put(m.getId(), m.getLevelCode());
            }
        }
        in.setMemberLevels(levels);
        in.setSongCount(Math.toIntExact(auditPlayRecordMapper.selectCount(KaraokePlayRecordDO::getBusinessDate, businessDate)));
        in.setAnomalies(anomalyEventMapper.selectListByBusinessDate(businessDate, null, null));
        in.setSensitiveOps(sensitiveOpLogMapper.selectListByBusinessDate(businessDate));
        in.setCancelOverrideCount((int) auditCancelAuditMapper.selectListByBusinessDate(businessDate).stream()
                .filter(a -> Boolean.TRUE.equals(a.getOverridden())).count());
        return in;
    }

    public StoreDailyReportDO get(LocalDate businessDate) {
        return storeDailyReportMapper.selectByBusinessDate(businessDate);
    }

    public List<StoreDailyDimDO> dims(LocalDate businessDate, String dimType) {
        return storeDailyDimMapper.selectListByBusinessDate(businessDate, dimType);
    }

    public List<StoreDailyReportDO> range(LocalDate from, LocalDate to) {
        return storeDailyReportMapper.selectListByRange(from, to);
    }

    /** 当前营业日之前、已到生成时间但还没有日报的营业日（定时任务补生成） */
    public List<LocalDate> pendingDates(StoreDO store, int catchUpDays, int delayMinutes) {
        LocalDate today = auditClock.businessDate(store);
        List<LocalDate> out = new ArrayList<>();
        for (int i = catchUpDays; i >= 1; i--) {
            LocalDate d = today.minusDays(i);
            if (dayEnded(store, d, delayMinutes) && storeDailyReportMapper.selectByBusinessDate(d) == null) {
                out.add(d);
            }
        }
        return out;
    }

    LocalDateTime nowUtc() {
        return auditClock.nowUtc();
    }

}
