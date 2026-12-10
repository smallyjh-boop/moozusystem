package cn.iocoder.yudao.module.platform.service.billing;

import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.module.platform.dal.dataobject.*;
import cn.iocoder.yudao.module.platform.dal.mysql.*;
import cn.iocoder.yudao.module.platform.framework.PlatformClock;
import cn.iocoder.yudao.module.platform.framework.PlatformProperties;
import cn.iocoder.yudao.module.platform.service.entitlement.BrandUsageService;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.platform.enums.PlatformErrorCodes.*;
import static cn.iocoder.yudao.module.platform.service.billing.BillingCalculator.*;

/**
 * 订阅计费：定时任务按周期出账（提前 bill-lead-days 天）、包房超额按天后付、中途增减折算并入、代理商分成；
 * 付款（续费）顺延已付到并立即恢复；状态机推进（到期 → 宽限 → 只读）。
 */
@Slf4j
@Service
public class PlatformBillingService {

    public static final String BILL_UNPAID = "UNPAID";
    public static final String BILL_PAID = "PAID";
    public static final String BILL_TYPE_PERIOD = "PERIOD";

    @Resource
    private SubscriptionMapper subscriptionMapper;
    @Resource
    private PlanMapper planMapper;
    @Resource
    private PlatformBillMapper platformBillMapper;
    @Resource
    private PlatformBillItemMapper platformBillItemMapper;
    @Resource
    private PendingChargeMapper pendingChargeMapper;
    @Resource
    private UsageDailyMapper usageDailyMapper;
    @Resource
    private UsageCounterMapper usageCounterMapper;
    @Resource
    private AgentBrandMapper agentBrandMapper;
    @Resource
    private AgentCommissionMapper commissionMapper;
    @Resource
    private BrandUsageService usageService;
    @Resource
    private SubscriptionStatusService statusService;
    @Resource
    private PlatformClock platformClock;
    @Resource
    private PlatformProperties platformProperties;
    @Resource
    private TransactionTemplate transactionTemplate;

    /** 一次计费循环的结果 */
    public record CycleResult(int subscriptions, int billsGenerated, int statusChanged, List<String> errors) {
    }

    /**
     * 计费循环（定时任务 / 调试接口调用）：逐个订阅 快照用量 → 需要时出下一期账单 → 推进状态。单个品牌失败不影响其他品牌。
     */
    public CycleResult runCycle() {
        int bills = 0;
        int changed = 0;
        List<String> errors = new ArrayList<>();
        List<SubscriptionDO> subs = subscriptionMapper.selectListNotCancelled();
        for (SubscriptionDO sub : subs) {
            try {
                usageService.snapshot(sub);
                LocalDateTime now = platformClock.nowUtc();
                if (!now.isBefore(sub.getPaidUntilUtc().minusDays(platformProperties.getBilling().getBillLeadDays()))
                        && platformBillMapper.selectPeriodBill(sub.getId(), sub.getPaidUntilUtc()) == null) {
                    transactionTemplate.executeWithoutResult(s -> generatePeriodBill(sub, sub.getPaidUntilUtc(), now));
                    bills++;
                }
                if (refreshStatus(subscriptionMapper.selectById(sub.getId()))) {
                    changed++;
                }
            } catch (RuntimeException e) {
                log.error("[runCycle][品牌 {} 计费失败]", sub.getBrandTenantId(), e);
                errors.add(sub.getBrandTenantId() + ": " + e.getMessage());
            }
        }
        return new CycleResult(subs.size(), bills, changed, errors);
    }

    /** 按状态机推进存储的状态（接口层守卫实时判断，不依赖这里） */
    public boolean refreshStatus(SubscriptionDO sub) {
        Instant now = platformClock.now();
        String status = statusService.evaluate(sub, now);
        if (Objects.equals(status, sub.getStatus())) {
            return false;
        }
        var update = Wrappers.<SubscriptionDO>lambdaUpdate().eq(SubscriptionDO::getId, sub.getId())
                .eq(SubscriptionDO::getStatus, sub.getStatus())
                .set(SubscriptionDO::getStatus, status)
                .set(SubscriptionDO::getReadonlyAtUtc, SubscriptionStates.READONLY.equals(status)
                        ? LocalDateTime.ofInstant(statusService.brandReadonlyAt(sub), ZoneOffset.UTC) : null);
        return subscriptionMapper.update(null, update) > 0;
    }

    /**
     * 出一期账单（幂等：同一订阅同一周期只出一张）。
     * 明细：周期费（按购买的门店数 / 包房数，未设配额按实际数）+ 包房超额（用量窗口内按天后付）+ 短信 / AI 超额（已结束周期）
     * + 待入账的中途增减折算。生成时按当时生效的代理商归属生成分成记录。
     */
    @Transactional(rollbackFor = Exception.class)
    public PlatformBillDO generatePeriodBill(SubscriptionDO sub, LocalDateTime periodStart, LocalDateTime now) {
        PlatformBillDO existing = platformBillMapper.selectPeriodBill(sub.getId(), periodStart);
        if (existing != null) {
            return existing;
        }
        PlanDO plan = planMapper.selectById(sub.getPlanId());
        LocalDateTime periodEnd = periodEnd(periodStart, sub.getBillingCycle());
        Long brand = sub.getBrandTenantId();
        long[] counts = TenantUtils.execute(brand, () -> new long[]{usageService.countStores(), usageService.countRooms()});
        int storeQty = sub.getStoreQuota() != null ? sub.getStoreQuota() : (int) counts[0];
        int roomQty = sub.getRoomQuota() != null ? sub.getRoomQuota() : (int) counts[1];
        List<ChargeLine> lines = new ArrayList<>(periodCharges(plan, sub.getBillingCycle(), storeQty, roomQty));
        int months = monthsCharged(plan, sub.getBillingCycle());

        // 包房超额（后付）：用量窗口 [上一张账单的窗口结束 与 首个付费期开始 的较晚者, 今天)
        LocalDate today = now.toLocalDate();
        LocalDate usageFrom = today;
        PlatformBillDO prev = platformBillMapper.selectLatestPeriodBill(sub.getId());
        if (prev != null) {
            PlatformBillDO first = platformBillMapper.selectFirstPeriodBill(sub.getId());
            LocalDate firstPaidStart = first.getPeriodStartUtc().toLocalDate();
            LocalDate from = prev.getUsageToDate() == null || prev.getUsageToDate().isBefore(firstPaidStart)
                    ? firstPaidStart : prev.getUsageToDate();
            usageFrom = from.isAfter(today) ? today : from;
            long roomDays = overageRoomDays(usageDailyMapper.selectListForWindow(brand, usageFrom, today), usageFrom, today);
            if (roomDays > 0) {
                long days = periodDays(sub.getPeriodStartUtc(), sub.getPaidUntilUtc());
                lines.add(new ChargeLine(ITEM_ROOM_OVERAGE, "包房超额 " + roomDays + " 间·天（" + usageFrom + " 至 "
                        + today.minusDays(1) + "，按本期 " + days + " 天折算）", roomDays, plan.getMonthlyRoomOveragePrice(),
                        prorate(roomDays, plan.getMonthlyRoomOveragePrice(), months, 1, days)));
            }
        }

        // 短信 / AI 超额：已结束周期、未计费的用量计数（品牌级表，在品牌上下文中读写）
        List<UsageCounterDO> counters = TenantUtils.execute(brand,
                () -> usageCounterMapper.selectUnbilledBefore(sub.getPeriodStartUtc()));
        List<UsageCounterDO> billedCounters = new ArrayList<>();
        for (UsageCounterDO c : counters) {
            boolean sms = "SMS".equals(c.getQuotaKey());
            Integer quota = sms ? sub.getSmsQuota() : sub.getAiQuota();
            long price = sms ? plan.getSmsOveragePrice() : plan.getAiOveragePrice();
            billedCounters.add(c);
            if (quota == null || c.getUsed() <= quota) {
                continue;
            }
            long over = c.getUsed() - quota;
            lines.add(new ChargeLine(sms ? ITEM_SMS_OVERAGE : ITEM_AI_OVERAGE,
                    (sms ? "短信" : "AI 调用") + "超额 " + over + "（" + c.getPeriodStartUtc().toLocalDate() + " 起的周期）",
                    over, price, over * price));
        }

        // 中途增减折算
        List<PendingChargeDO> pending = pendingChargeMapper.selectUnbilled(sub.getId());
        for (PendingChargeDO p : pending) {
            lines.add(new ChargeLine(p.getItemType(), p.getDescription(), p.getQuantity(), p.getUnitPrice(), p.getAmount()));
        }

        PlatformBillDO bill = new PlatformBillDO();
        bill.setBillNo("PB" + IdWorker.getIdStr());
        bill.setBrandTenantId(brand);
        bill.setSubscriptionId(sub.getId());
        bill.setBillType(BILL_TYPE_PERIOD);
        bill.setPeriodStartUtc(periodStart);
        bill.setPeriodEndUtc(periodEnd);
        bill.setCurrency(sub.getCurrency());
        bill.setAmount(lines.stream().mapToLong(ChargeLine::amount).sum());
        bill.setStatus(BILL_UNPAID);
        bill.setDueAtUtc(periodStart);
        bill.setUsageFromDate(usageFrom);
        bill.setUsageToDate(today);
        platformBillMapper.insert(bill);
        for (ChargeLine l : lines) {
            PlatformBillItemDO item = new PlatformBillItemDO();
            item.setBillId(bill.getId());
            item.setBrandTenantId(brand);
            item.setItemType(l.itemType());
            item.setDescription(l.description());
            item.setQuantity(l.quantity());
            item.setUnitPrice(l.unitPrice());
            item.setAmount(l.amount());
            platformBillItemMapper.insert(item);
        }
        for (PendingChargeDO p : pending) {
            PendingChargeDO update = new PendingChargeDO();
            update.setId(p.getId());
            update.setBillId(bill.getId());
            pendingChargeMapper.updateById(update);
        }
        TenantUtils.execute(brand, () -> billedCounters.forEach(c -> {
            UsageCounterDO update = new UsageCounterDO();
            update.setId(c.getId());
            update.setBilledBillId(bill.getId());
            usageCounterMapper.updateById(update);
        }));
        createCommission(bill, now);
        return bill;
    }

    /** 按出账时生效的代理商归属生成分成记录（分成生效期） */
    private void createCommission(PlatformBillDO bill, LocalDateTime now) {
        AgentBrandDO link = agentBrandMapper.selectEffective(bill.getBrandTenantId(), now);
        if (link == null) {
            return;
        }
        AgentCommissionDO c = new AgentCommissionDO();
        c.setAgentId(link.getAgentId());
        c.setBrandTenantId(bill.getBrandTenantId());
        c.setBillId(bill.getId());
        c.setAgentBrandId(link.getId());
        c.setCurrency(bill.getCurrency());
        c.setBillAmount(bill.getAmount());
        c.setCommissionBps(link.getCommissionBps());
        c.setCommissionAmount(commission(bill.getAmount(), link.getCommissionBps()));
        c.setStatus("PENDING");
        commissionMapper.insert(c);
    }

    /**
     * 登记付款（续费）：只能付紧接当前已付期的那张账单；条件更新防重复付款（并发付同一张只有一次成功）。
     * 付款后已付到顺延到账单周期结束、退出试用、宽限期重算、只读立即解除，分成转为可结算。
     */
    @Transactional(rollbackFor = Exception.class)
    public SubscriptionDO payBill(Long billId, String payRef) {
        PlatformBillDO bill = platformBillMapper.selectById(billId);
        if (bill == null) {
            throw exception(BILL_NOT_EXISTS);
        }
        SubscriptionDO sub = subscriptionMapper.selectOneForUpdate(SubscriptionDO::getId, bill.getSubscriptionId());
        if (!BILL_UNPAID.equals(platformBillMapper.selectById(billId).getStatus())) {
            throw exception(BILL_NOT_UNPAID);
        }
        if (!bill.getPeriodStartUtc().equals(sub.getPaidUntilUtc())) {
            throw exception(BILL_NOT_NEXT_PERIOD);
        }
        LocalDateTime now = platformClock.nowUtc();
        int rows = platformBillMapper.update(null, Wrappers.<PlatformBillDO>lambdaUpdate()
                .eq(PlatformBillDO::getId, billId).eq(PlatformBillDO::getStatus, BILL_UNPAID)
                .set(PlatformBillDO::getStatus, BILL_PAID).set(PlatformBillDO::getPaidAtUtc, now)
                .set(PlatformBillDO::getPayRef, payRef));
        if (rows != 1) {
            throw exception(BILL_NOT_UNPAID);
        }
        LocalDateTime paidUntil = bill.getPeriodEndUtc();
        rows = subscriptionMapper.update(null, Wrappers.<SubscriptionDO>lambdaUpdate()
                .eq(SubscriptionDO::getId, sub.getId()).eq(SubscriptionDO::getPaidUntilUtc, sub.getPaidUntilUtc())
                .set(SubscriptionDO::getPeriodStartUtc, bill.getPeriodStartUtc())
                .set(SubscriptionDO::getPaidUntilUtc, paidUntil)
                .set(SubscriptionDO::getInTrial, false)
                .set(SubscriptionDO::getGraceEndUtc, paidUntil.plusDays(sub.getGraceDays()))
                .set(SubscriptionDO::getReadonlyAtUtc, null));
        if (rows != 1) {
            throw exception(BILL_NOT_NEXT_PERIOD);
        }
        commissionMapper.update(null, Wrappers.<AgentCommissionDO>lambdaUpdate()
                .eq(AgentCommissionDO::getBillId, billId).eq(AgentCommissionDO::getStatus, "PENDING")
                .set(AgentCommissionDO::getStatus, "PAYABLE"));
        SubscriptionDO updated = subscriptionMapper.selectById(sub.getId());
        refreshStatus(updated);
        return subscriptionMapper.selectById(sub.getId());
    }

    public PlatformBillDO getBill(Long id) {
        return platformBillMapper.selectById(id);
    }

    public List<PlatformBillDO> getBillList(Long brandTenantId) {
        return platformBillMapper.selectListByBrand(brandTenantId);
    }

    public List<PlatformBillItemDO> getBillItems(Long billId) {
        return platformBillItemMapper.selectListByBill(billId);
    }

}
