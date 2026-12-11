package cn.iocoder.yudao.module.member.service;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.module.member.dal.dataobject.*;
import cn.iocoder.yudao.module.member.dal.mysql.*;
import cn.iocoder.yudao.module.member.framework.MemberBenefitConfigKeys;
import cn.iocoder.yudao.module.member.framework.MemberBenefitConfigKeys.PointsExpiryPolicy;
import cn.iocoder.yudao.module.store.service.config.MoozuConfigService;
import jakarta.annotation.Resource;
import lombok.Data;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.member.enums.MemberBenefitErrorCodes.*;
import static cn.iocoder.yudao.module.member.enums.MemberErrorCodes.MEMBER_NOT_EXISTS;

/**
 * 会员积分（品牌级）。
 * <ul>
 *     <li>同一会员的积分变动先锁会员行（SELECT ... FOR UPDATE）串行化，再条件原子更新余额（balance >= n），流水只追加、记变动后余额</li>
 *     <li>每笔获得一个批次（lot），使用时按到期日先后扣减；过期任务按批次清零写 EXPIRE 流水（配置 member.points.expiryPolicy）</li>
 *     <li>幂等：流水幂等键唯一；结账获得为 earn:bill:&lt;账单&gt;，同一账单只得一次</li>
 *     <li>*InTransaction 方法必须在调用方事务内执行（结账、核销与账单同一事务）</li>
 * </ul>
 * 锁顺序：调用方先锁账单行再进来锁会员行（与结账时的到店统计一致），避免死锁。
 */
@Service
public class BrandMemberPointsService {

    @Resource
    private BrandMemberMapper memberMapper;
    @Resource
    private BrandMemberPointsAccountMapper pointsAccountMapper;
    @Resource
    private BrandMemberPointsLotMapper pointsLotMapper;
    @Resource
    private BrandMemberPointsLedgerMapper pointsLedgerMapper;
    @Resource
    private MoozuConfigService moozuConfigService;
    @Resource
    private TransactionTemplate transactionTemplate;

    @Data
    public static class Summary {
        private Long memberId;
        private long balance;
        /** 未过期可用（余额中可能含已到期但过期任务尚未处理的部分） */
        private long available;
        private long totalEarned;
        private long totalUsed;
        private long totalExpired;
        /** 最近一批将到期的积分与日期 */
        private Long nextExpiringPoints;
        private LocalDate nextExpiringOn;
    }

    // ==================== 查询 ====================

    public Summary summary(Long memberId, LocalDate today) {
        if (memberMapper.selectById(memberId) == null) {
            throw exception(MEMBER_NOT_EXISTS);
        }
        Summary s = new Summary();
        s.setMemberId(memberId);
        BrandMemberPointsAccountDO account = pointsAccountMapper.selectByMember(memberId);
        if (account != null) {
            s.setBalance(account.getBalance());
            s.setTotalEarned(account.getTotalEarned());
            s.setTotalUsed(account.getTotalUsed());
            s.setTotalExpired(account.getTotalExpired());
        }
        List<BrandMemberPointsLotDO> lots = pointsLotMapper.selectAvailable(memberId, today);
        s.setAvailable(lots.stream().mapToLong(BrandMemberPointsLotDO::getRemaining).sum());
        lots.stream().filter(l -> l.getExpiresOn() != null).findFirst().ifPresent(l -> {
            s.setNextExpiringOn(l.getExpiresOn());
            s.setNextExpiringPoints(lots.stream().filter(x -> l.getExpiresOn().equals(x.getExpiresOn()))
                    .mapToLong(BrandMemberPointsLotDO::getRemaining).sum());
        });
        return s;
    }

    public List<BrandMemberPointsLedgerDO> ledger(Long memberId) {
        return pointsLedgerMapper.selectListByMember(memberId);
    }

    public BrandMemberPointsLedgerDO getLedgerByKey(String key) {
        return pointsLedgerMapper.selectByIdempotencyKey(key);
    }

    /** 按品牌配置的过期策略计算一笔积分的到期日（该日起不可用） */
    public LocalDate expiresOn(LocalDate businessDate) {
        PointsExpiryPolicy policy = moozuConfigService.getEnum(MemberBenefitConfigKeys.POINTS_EXPIRY_POLICY, PointsExpiryPolicy.class);
        return switch (policy) {
            case NONE -> null;
            case ROLLING_DAYS -> businessDate.plusDays(moozuConfigService.getInt(MemberBenefitConfigKeys.POINTS_EXPIRY_DAYS));
            case ANNUAL -> LocalDate.of(businessDate.getYear() + 2, 1, 1);
        };
    }

    // ==================== 变动（调用方事务内） ====================

    /**
     * 获得积分（EARN / IMPORT / ADJUST 正数）：锁会员 → 账户累加 → 写流水 → 生成批次。幂等键重复返回已有流水；points <= 0 返回 null。
     */
    public BrandMemberPointsLedgerDO earnInTransaction(Long memberId, long points, String entryType, String bizType,
                                                       Long bizId, Long storeId, String ruleId, Long ruleVersion,
                                                       String detail, LocalDate expiresOn, String key,
                                                       LocalDateTime nowUtc) {
        BrandMemberPointsLedgerDO existing = pointsLedgerMapper.selectByIdempotencyKey(key);
        if (existing != null) {
            return existing;
        }
        if (points <= 0) {
            return null;
        }
        BrandMemberPointsAccountDO account = lockAccount(memberId);
        pointsAccountMapper.earn(account.getId(), points);
        BrandMemberPointsLedgerDO ledger = insertLedger(memberId, entryType, points, account.getBalance() + points,
                bizType, bizId, storeId, ruleId, ruleVersion, detail, key, nowUtc);
        BrandMemberPointsLotDO lot = new BrandMemberPointsLotDO();
        lot.setMemberId(memberId);
        lot.setEarnedPoints(points);
        lot.setRemaining(points);
        lot.setExpiresOn(expiresOn);
        lot.setLedgerId(ledger.getId());
        pointsLotMapper.insert(lot);
        return ledger;
    }

    /**
     * 使用积分（REDEEM 抵现 / EXCHANGE 兑换 / ADJUST 扣减）：锁会员 → 未过期批次合计必须足够 → 按到期先后扣批次 →
     * 账户条件原子扣减 → 写流水。幂等键重复返回已有流水。
     */
    public BrandMemberPointsLedgerDO useInTransaction(Long memberId, long points, String entryType, String bizType,
                                                      Long bizId, Long storeId, String detail, String key,
                                                      LocalDate today, LocalDateTime nowUtc) {
        BrandMemberPointsLedgerDO existing = pointsLedgerMapper.selectByIdempotencyKey(key);
        if (existing != null) {
            return existing;
        }
        if (points <= 0) {
            throw exception(POINTS_INVALID);
        }
        BrandMemberPointsAccountDO account = lockAccount(memberId);
        List<BrandMemberPointsLotDO> lots = pointsLotMapper.selectAvailable(memberId, today);
        if (lots.stream().mapToLong(BrandMemberPointsLotDO::getRemaining).sum() < points) {
            throw exception(POINTS_NOT_ENOUGH);
        }
        long left = points;
        for (BrandMemberPointsLotDO lot : lots) {
            if (left == 0) {
                break;
            }
            long take = Math.min(left, lot.getRemaining());
            if (pointsLotMapper.take(lot.getId(), take) != 1) {
                throw exception(POINTS_NOT_ENOUGH);
            }
            left -= take;
        }
        if (pointsAccountMapper.use(account.getId(), points) != 1) {
            throw exception(POINTS_NOT_ENOUGH);
        }
        return insertLedger(memberId, entryType, -points, account.getBalance() - points, bizType, bizId, storeId,
                null, null, detail, key, nowUtc);
    }

    /**
     * 归还抵现（调用方事务内，取消结账 / 撤销抵扣）：按使用流水的幂等键找到记录，加回积分（新批次，按策略重新计算到期），写 RELEASE 流水。
     * 没有对应使用记录或已归还过则什么都不做。
     */
    public void releaseInTransaction(String useKey, String releaseKey, Long storeId, LocalDate today,
                                     LocalDateTime nowUtc) {
        BrandMemberPointsLedgerDO used = pointsLedgerMapper.selectByIdempotencyKey(useKey);
        if (used == null || pointsLedgerMapper.selectByIdempotencyKey(releaseKey) != null) {
            return;
        }
        long points = -used.getPointsDelta();
        BrandMemberPointsAccountDO account = lockAccount(used.getMemberId());
        pointsAccountMapper.giveBack(account.getId(), points);
        BrandMemberPointsLedgerDO ledger = insertLedger(used.getMemberId(), BrandMemberPointsLedgerDO.RELEASE, points,
                account.getBalance() + points, used.getBizType(), used.getBizId(), storeId, null, null,
                "归还：" + useKey, releaseKey, nowUtc);
        BrandMemberPointsLotDO lot = new BrandMemberPointsLotDO();
        lot.setMemberId(used.getMemberId());
        lot.setEarnedPoints(points);
        lot.setRemaining(points);
        lot.setExpiresOn(expiresOn(today));
        lot.setLedgerId(ledger.getId());
        pointsLotMapper.insert(lot);
    }

    /** 手工调整（自带事务）：正数为补发，负数为扣减；必须填原因 */
    public BrandMemberPointsLedgerDO adjust(Long memberId, long delta, String reason, String key, LocalDate today,
                                            LocalDateTime nowUtc) {
        if (delta == 0 || StrUtil.isBlank(reason)) {
            throw exception(POINTS_INVALID);
        }
        String detail = StrUtil.maxLength(reason.trim(), 250);
        return transactionTemplate.execute(status -> delta > 0
                ? earnInTransaction(memberId, delta, BrandMemberPointsLedgerDO.ADJUST, "ADJUST", null, null, null, null,
                detail, expiresOn(today), key, nowUtc)
                : useInTransaction(memberId, -delta, BrandMemberPointsLedgerDO.ADJUST, "ADJUST", null, null, detail, key,
                today, nowUtc));
    }

    /** 过期任务：到期批次逐个（各自事务）清零，账户扣减并写 EXPIRE 流水。返回过期积分总数 */
    public long expireDue(LocalDate today, LocalDateTime nowUtc) {
        long total = 0;
        for (BrandMemberPointsLotDO lot : pointsLotMapper.selectExpired(today)) {
            Long n = transactionTemplate.execute(status -> {
                BrandMemberPointsAccountDO account = lockAccount(lot.getMemberId());
                BrandMemberPointsLotDO fresh = pointsLotMapper.selectById(lot.getId());
                long remaining = fresh.getRemaining();
                if (remaining <= 0) {
                    return 0L;
                }
                if (pointsLotMapper.take(lot.getId(), remaining) != 1 || pointsAccountMapper.expire(account.getId(), remaining) != 1) {
                    throw exception(POINTS_NOT_ENOUGH);
                }
                insertLedger(lot.getMemberId(), BrandMemberPointsLedgerDO.EXPIRE, -remaining,
                        account.getBalance() - remaining, "LOT", lot.getId(), null, null, null,
                        "到期日 " + lot.getExpiresOn(), "expire:lot:" + lot.getId(), nowUtc);
                return remaining;
            });
            total += n == null ? 0 : n;
        }
        return total;
    }

    // ==================== 内部 ====================

    /** 锁会员行（串行化同一会员的积分变动），返回积分账户（没有则创建；持锁期间不会并发创建） */
    private BrandMemberPointsAccountDO lockAccount(Long memberId) {
        BrandMemberDO member = memberMapper.selectOneForUpdate(BrandMemberDO::getId, memberId);
        if (member == null) {
            throw exception(MEMBER_NOT_EXISTS);
        }
        BrandMemberPointsAccountDO account = pointsAccountMapper.selectByMember(memberId);
        if (account == null) {
            account = new BrandMemberPointsAccountDO();
            account.setMemberId(memberId);
            account.setBalance(0L);
            account.setTotalEarned(0L);
            account.setTotalUsed(0L);
            account.setTotalExpired(0L);
            pointsAccountMapper.insert(account);
        }
        return account;
    }

    private BrandMemberPointsLedgerDO insertLedger(Long memberId, String type, long delta, long balanceAfter,
                                                   String bizType, Long bizId, Long storeId, String ruleId,
                                                   Long ruleVersion, String detail, String key, LocalDateTime nowUtc) {
        BrandMemberPointsLedgerDO ledger = new BrandMemberPointsLedgerDO();
        ledger.setMemberId(memberId);
        ledger.setEntryType(type);
        ledger.setPointsDelta(delta);
        ledger.setBalanceAfter(balanceAfter);
        ledger.setBizType(bizType);
        ledger.setBizId(bizId);
        ledger.setOccurredStoreId(storeId);
        ledger.setRuleId(ruleId);
        ledger.setRuleVersion(ruleVersion);
        ledger.setDetail(detail);
        ledger.setIdempotencyKey(key);
        // nowUtc 由调用方在加锁前取得；并发时可能早于刚入账的上一条。持锁写入时不早于上一条，保证"按时间排序 = 入账顺序"
        LocalDateTime latest = pointsLedgerMapper.selectLatestCreatedAt(memberId);
        ledger.setCreatedAtUtc(latest != null && latest.isAfter(nowUtc) ? latest : nowUtc);
        pointsLedgerMapper.insert(ledger);
        return ledger;
    }

}
