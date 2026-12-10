package cn.iocoder.yudao.module.trade.service.reconcile;

import cn.iocoder.yudao.module.trade.dal.dataobject.*;
import cn.iocoder.yudao.module.trade.dal.mysql.*;
import jakarta.annotation.Resource;
import lombok.Data;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.*;

/**
 * 每日对账：
 * 1. 储值（品牌级）：每个账户的流水合计 = 当前余额（本金、赠送金分别核对）
 * 2. 账单（当前门店、指定营业日）：已结账单 应收 = 明细合计（含并入账单）、实收 = 成功支付合计 = 应收
 * 3. 误开台取消的账单：不得有任何收款
 */
@Service
public class ReconcileService {

    @Resource
    private SvAccountMapper accountMapper;
    @Resource
    private SvLedgerMapper ledgerMapper;
    @Resource
    private BillMapper billMapper;
    @Resource
    private BillItemMapper itemMapper;
    @Resource
    private BillPaymentMapper paymentMapper;
    @Resource
    private RoomSessionMapper sessionMapper;
    /** 扩展检查（支付模块等），交易模块不依赖实现 */
    @Resource
    private org.springframework.beans.factory.ObjectProvider<ReconcileCheck> reconcileChecks;

    @Data
    public static class Report {
        private LocalDate businessDate;
        private int svAccountsChecked;
        private int paidBillsChecked;
        private int cancelledBillsChecked;
        private long paidAmountTotal;
        private List<String> mismatches = new ArrayList<>();

        public boolean isBalanced() {
            return mismatches.isEmpty();
        }
    }

    public Report daily(LocalDate businessDate) {
        Report report = new Report();
        report.setBusinessDate(businessDate);
        checkStoredValue(report);
        checkBills(report, businessDate);
        reconcileChecks.orderedStream().forEach(c -> c.check(businessDate, report.getMismatches()));
        return report;
    }

    private void checkStoredValue(Report report) {
        Map<Long, long[]> sums = new HashMap<>();
        for (Map<String, Object> row : ledgerMapper.sumByAccount()) {
            sums.put(((Number) row.get("account_id")).longValue(), new long[]{
                    ((Number) row.get("principal_sum")).longValue(), ((Number) row.get("bonus_sum")).longValue()});
        }
        for (SvAccountDO account : accountMapper.selectList()) {
            long[] sum = sums.getOrDefault(account.getId(), new long[]{0, 0});
            if (sum[0] != account.getPrincipalBalance() || sum[1] != account.getBonusBalance()) {
                report.getMismatches().add(String.format("储值账户 %d：余额 本金%d/赠送%d，流水合计 本金%d/赠送%d",
                        account.getId(), account.getPrincipalBalance(), account.getBonusBalance(), sum[0], sum[1]));
            }
            report.setSvAccountsChecked(report.getSvAccountsChecked() + 1);
        }
    }

    private void checkBills(Report report, LocalDate businessDate) {
        for (BillDO bill : billMapper.selectListByBusinessDate(businessDate)) {
            if ("CANCELLED".equals(bill.getStatus())) {
                long paid = paymentMapper.selectListByBillId(bill.getId()).stream()
                        .filter(p -> "SUCCESS".equals(p.getStatus())).mapToLong(BillPaymentDO::getAmount).sum();
                if (paid != 0 || bill.getPaidAmount() != 0) {
                    report.getMismatches().add(String.format("已取消账单 %d 有收款：已收字段 %d，支付合计 %d",
                            bill.getId(), bill.getPaidAmount(), paid));
                }
                report.setCancelledBillsChecked(report.getCancelledBillsChecked() + 1);
                continue;
            }
            if (!"PAID".equals(bill.getStatus())) {
                continue;
            }
            List<Long> billIds = new ArrayList<>();
            billIds.add(bill.getId());
            sessionMapper.selectListByMergedInto(bill.getSessionId()).forEach(s -> {
                BillDO merged = billMapper.selectBySessionId(s.getId());
                if (merged != null) {
                    billIds.add(merged.getId());
                }
            });
            long itemSum = itemMapper.selectListByBillIds(billIds).stream().mapToLong(BillItemDO::getAmount).sum();
            long paySum = paymentMapper.selectListByBillId(bill.getId()).stream()
                    .filter(p -> "SUCCESS".equals(p.getStatus())).mapToLong(BillPaymentDO::getAmount).sum();
            if (itemSum != bill.getAmountDue() || paySum != bill.getAmountDue() || bill.getPaidAmount() != paySum) {
                report.getMismatches().add(String.format("账单 %d：应收 %d，明细合计 %d，已收字段 %d，支付合计 %d",
                        bill.getId(), bill.getAmountDue(), itemSum, bill.getPaidAmount(), paySum));
            }
            report.setPaidBillsChecked(report.getPaidBillsChecked() + 1);
            report.setPaidAmountTotal(report.getPaidAmountTotal() + paySum);
        }
    }

}
