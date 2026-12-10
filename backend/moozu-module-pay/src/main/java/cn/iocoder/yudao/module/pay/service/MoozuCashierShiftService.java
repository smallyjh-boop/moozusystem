package cn.iocoder.yudao.module.pay.service;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.module.pay.dal.dataobject.MoozuPayRefundDO;
import cn.iocoder.yudao.module.pay.dal.dataobject.MoozuPayShiftDO;
import cn.iocoder.yudao.module.pay.dal.mysql.MoozuPayRefundMapper;
import cn.iocoder.yudao.module.pay.dal.mysql.MoozuPayShiftMapper;
import cn.iocoder.yudao.module.pay.framework.MoozuPayMethods;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillPaymentDO;
import cn.iocoder.yudao.module.trade.dal.mysql.BillPaymentMapper;
import cn.iocoder.yudao.module.trade.service.reconcile.ReconcileService;
import jakarta.annotation.Resource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.pay.enums.MoozuPayErrorCodes.*;

/**
 * 交班：收银员上班（备用金）→ 当班期间的收款按经办人（收款记录 creator）和时间窗汇总，退款按退款经办人汇总 →
 * 交班录入实点现金，差额 = 实点 − (备用金 + 现金净收)，有差额必须写说明并写审计；交班后修正实点需 pay:shift:audit，写审计。
 * 营业日汇总把各班次、未交班收款与交易模块每日对账（ReconcileService）放在一起。
 */
@Service
public class MoozuCashierShiftService {

    @Resource
    private MoozuPayShiftMapper moozuPayShiftMapper;
    @Resource
    private MoozuPayRefundMapper moozuPayRefundMapper;
    @Resource
    private BillPaymentMapper billPaymentMapper;
    @Resource
    private ReconcileService reconcileService;
    @Resource
    private MoozuPayAuditService moozuPayAuditService;
    @Resource
    private MoozuPayStoreContext moozuPayStoreContext;
    @Resource
    private TransactionTemplate transactionTemplate;

    /** 一种收款方式的汇总 */
    public record MethodLine(String method, String name, int payCount, long collected, int refundCount, long refunded,
                             long net) {
    }

    public record ShiftSummary(List<MethodLine> methods, long collectedTotal, long refundedTotal, long netTotal,
                               long openingFloat, long cashNet, long expectedCash) {
    }

    public record ShiftView(MoozuPayShiftDO shift, ShiftSummary summary) {
    }

    public record DailySummary(LocalDate businessDate, List<ShiftView> shifts, List<MethodLine> shiftTotals,
                               List<MethodLine> dayTotals, List<String> uncoveredPayments, long uncoveredAmount,
                               boolean consistent, boolean reconcileBalanced, List<String> reconcileMismatches) {
    }

    public MoozuPayShiftDO open(long openingFloat) {
        Long user = moozuPayStoreContext.operatorId();
        if (moozuPayShiftMapper.selectOpenByCashier(user) != null) {
            throw exception(SHIFT_ALREADY_OPEN);
        }
        MoozuPayShiftDO s = new MoozuPayShiftDO();
        s.setCashierUserId(user);
        s.setCashierName(moozuPayStoreContext.operatorName());
        s.setStatus("OPEN");
        s.setBusinessDate(moozuPayStoreContext.businessDate());
        s.setCurrency(moozuPayStoreContext.store().getCurrency());
        s.setOpeningFloat(openingFloat);
        s.setOpenedAtUtc(moozuPayStoreContext.nowUtc());
        try {
            moozuPayShiftMapper.insert(s);
        } catch (DuplicateKeyException e) {
            throw exception(SHIFT_ALREADY_OPEN);
        }
        return s;
    }

    /** 我的当班（含实时汇总），没有返回 null */
    public ShiftView current() {
        MoozuPayShiftDO s = moozuPayShiftMapper.selectOpenByCashier(moozuPayStoreContext.operatorId());
        return s == null ? null : new ShiftView(s, summarize(s, moozuPayStoreContext.nowUtc()));
    }

    public ShiftView get(Long shiftId) {
        MoozuPayShiftDO s = require(shiftId);
        LocalDateTime to = "OPEN".equals(s.getStatus()) ? moozuPayStoreContext.nowUtc() : s.getClosedAtUtc();
        return new ShiftView(s, summarize(s, to));
    }

    /**
     * 交班。canAudit：有 pay:shift:audit（店长代交别人的班）。
     */
    public ShiftView close(Long shiftId, long countedCash, String diffReason, boolean canAudit) {
        MoozuPayShiftDO s = require(shiftId);
        if (!Objects.equals(s.getCashierUserId(), moozuPayStoreContext.operatorId()) && !canAudit) {
            throw exception(SHIFT_NOT_OWNER);
        }
        if (!"OPEN".equals(s.getStatus())) {
            throw exception(SHIFT_NOT_OPEN);
        }
        LocalDateTime now = moozuPayStoreContext.nowUtc();
        ShiftSummary summary = summarize(s, now);
        long diff = countedCash - summary.expectedCash();
        if (diff != 0 && StrUtil.isBlank(diffReason)) {
            throw exception(SHIFT_DIFF_REASON_REQUIRED, diff);
        }
        transactionTemplate.executeWithoutResult(tx -> {
            if (moozuPayShiftMapper.close(shiftId, now, summary.expectedCash(), countedCash, diff,
                    StrUtil.maxLength(diffReason, 250), JsonUtils.toJsonString(summary)) != 1) {
                throw exception(SHIFT_NOT_OPEN);
            }
            if (diff != 0) {
                moozuPayAuditService.record(MoozuPayAuditService.CASH_DIFF, "SHIFT", shiftId, diff, diffReason,
                        Map.of("expectedCash", summary.expectedCash()), Map.of("countedCash", countedCash, "cashDiff", diff),
                        moozuPayStoreContext.operatorId());
            }
        });
        MoozuPayShiftDO closed = require(shiftId);
        return new ShiftView(closed, summary);
    }

    /** 交班后修正实点现金（店长，必填原因，写审计前后值） */
    public MoozuPayShiftDO adjustCash(Long shiftId, long countedCash, String reason) {
        if (StrUtil.isBlank(reason)) {
            throw exception(SHIFT_DIFF_REASON_REQUIRED, "修正");
        }
        MoozuPayShiftDO s = require(shiftId);
        if (!"CLOSED".equals(s.getStatus())) {
            throw exception(SHIFT_NOT_CLOSED);
        }
        long diff = countedCash - s.getExpectedCash();
        transactionTemplate.executeWithoutResult(tx -> {
            if (moozuPayShiftMapper.adjustCash(shiftId, countedCash, diff, StrUtil.maxLength(reason, 250)) != 1) {
                throw exception(SHIFT_NOT_CLOSED);
            }
            moozuPayAuditService.record(MoozuPayAuditService.CASH_ADJUST, "SHIFT", shiftId, diff, reason,
                    Map.of("countedCash", s.getCountedCash(), "cashDiff", s.getCashDiff()),
                    Map.of("countedCash", countedCash, "cashDiff", diff), moozuPayStoreContext.operatorId());
        });
        return require(shiftId);
    }

    public List<MoozuPayShiftDO> list(LocalDate businessDate) {
        return moozuPayShiftMapper.selectListByBusinessDate(businessDate);
    }

    /** 营业日汇总：各班次 + 营业日收款 / 退款（按方式）+ 未交班收款 + 交易每日对账 */
    public DailySummary daily(LocalDate businessDate) {
        LocalDateTime now = moozuPayStoreContext.nowUtc();
        List<MoozuPayShiftDO> shifts = moozuPayShiftMapper.selectListByBusinessDate(businessDate);
        List<ShiftView> views = new ArrayList<>();
        for (MoozuPayShiftDO s : shifts) {
            views.add(new ShiftView(s, summarize(s, "OPEN".equals(s.getStatus()) ? now : s.getClosedAtUtc())));
        }
        // 营业日收款（账单营业日）与退款（退款营业日）
        List<BillPaymentDO> dayPayments = billPaymentMapper.selectListByBusinessDate(businessDate).stream()
                .filter(p -> p.getAmount() > 0 && "SUCCESS".equals(p.getStatus())).toList();
        List<MoozuPayRefundDO> dayRefunds = moozuPayRefundMapper.selectListByBusinessDate(businessDate).stream()
                .filter(r -> "SUCCESS".equals(r.getStatus())).toList();
        List<MethodLine> dayTotals = lines(dayPayments, dayRefunds);
        // 归属：收款的经办人在收款时刻有当班 → 已覆盖；否则未交班收款
        List<String> uncovered = new ArrayList<>();
        long uncoveredAmount = 0;
        long coveredAmount = 0;
        List<MoozuPayShiftDO> allShifts = new ArrayList<>(shifts);
        for (BillPaymentDO p : dayPayments) {
            boolean covered = allShifts.stream().anyMatch(s -> String.valueOf(s.getCashierUserId()).equals(p.getCreator())
                    && !p.getPaidAtUtc().isBefore(s.getOpenedAtUtc())
                    && (s.getClosedAtUtc() == null || p.getPaidAtUtc().isBefore(s.getClosedAtUtc())));
            if (covered) {
                coveredAmount += p.getAmount();
            } else {
                uncovered.add(String.format("收款 %d（%s %d，经办人 %s）", p.getId(), MoozuPayMethods.displayName(p.getMethod()),
                        p.getAmount(), StrUtil.blankToDefault(p.getCreator(), "无")));
                uncoveredAmount += p.getAmount();
            }
        }
        long dayCollected = dayTotals.stream().mapToLong(MethodLine::collected).sum();
        Map<String, MethodLine> shiftTotals = new LinkedHashMap<>();
        for (ShiftView v : views) {
            for (MethodLine l : v.summary().methods()) {
                shiftTotals.merge(l.method(), l, (a, b) -> new MethodLine(a.method(), a.name(), a.payCount() + b.payCount(),
                        a.collected() + b.collected(), a.refundCount() + b.refundCount(), a.refunded() + b.refunded(),
                        a.net() + b.net()));
            }
        }
        ReconcileService.Report reconcile = reconcileService.daily(businessDate);
        return new DailySummary(businessDate, views, new ArrayList<>(shiftTotals.values()), dayTotals, uncovered,
                uncoveredAmount, coveredAmount + uncoveredAmount == dayCollected, reconcile.isBalanced(),
                reconcile.getMismatches());
    }

    // ==================== 汇总 ====================

    /** 班次汇总：[上班, to) 内经办人为该收银员的收款（正数行；撤销收款的负数行按退款计）与成功退款 */
    public ShiftSummary summarize(MoozuPayShiftDO s, LocalDateTime to) {
        String cashier = String.valueOf(s.getCashierUserId());
        List<BillPaymentDO> payments = billPaymentMapper.selectListByPaidAtBetween(s.getOpenedAtUtc(), to).stream()
                .filter(p -> cashier.equals(p.getCreator()) && p.getAmount() > 0 && "SUCCESS".equals(p.getStatus()))
                .toList();
        List<MoozuPayRefundDO> refunds = moozuPayRefundMapper.selectListSucceededBetween(s.getOpenedAtUtc(), to).stream()
                .filter(r -> Objects.equals(r.getOperatorUserId(), s.getCashierUserId())).toList();
        List<MethodLine> lines = lines(payments, refunds);
        long collected = lines.stream().mapToLong(MethodLine::collected).sum();
        long refunded = lines.stream().mapToLong(MethodLine::refunded).sum();
        long cashNet = lines.stream().filter(l -> MoozuPayMethods.CASH.equals(l.method())).mapToLong(MethodLine::net).sum();
        return new ShiftSummary(lines, collected, refunded, collected - refunded, s.getOpeningFloat(), cashNet,
                s.getOpeningFloat() + cashNet);
    }

    /** 按方式汇总：固定方式（现金、储值、微信、支付宝、美团、抖音、挂账扩展位）总在前面，其余方式追加 */
    static List<MethodLine> lines(List<BillPaymentDO> payments, List<MoozuPayRefundDO> refunds) {
        Map<String, long[]> acc = new LinkedHashMap<>();
        MoozuPayMethods.SUMMARY_ORDER.forEach(m -> acc.put(m, new long[4]));
        for (BillPaymentDO p : payments) {
            long[] a = acc.computeIfAbsent(p.getMethod(), k -> new long[4]);
            a[0]++;
            a[1] += p.getAmount();
        }
        for (MoozuPayRefundDO r : refunds) {
            long[] a = acc.computeIfAbsent(r.getMethod(), k -> new long[4]);
            a[2]++;
            a[3] += r.getAmount();
        }
        List<MethodLine> out = new ArrayList<>();
        acc.forEach((m, a) -> out.add(new MethodLine(m, MoozuPayMethods.displayName(m), (int) a[0], a[1], (int) a[2], a[3],
                a[1] - a[3])));
        return out;
    }

    private MoozuPayShiftDO require(Long id) {
        MoozuPayShiftDO s = moozuPayShiftMapper.selectById(id);
        if (s == null) {
            throw exception(SHIFT_NOT_EXISTS);
        }
        return s;
    }

}
