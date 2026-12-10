package cn.iocoder.yudao.module.member.service;

import cn.iocoder.yudao.module.member.dal.dataobject.BrandMemberDO;
import cn.iocoder.yudao.module.member.dal.dataobject.BrandMemberStoreStatDO;
import cn.iocoder.yudao.module.member.dal.dataobject.BrandMemberVisitDO;
import cn.iocoder.yudao.module.member.dal.mysql.BrandMemberMapper;
import cn.iocoder.yudao.module.member.dal.mysql.BrandMemberStoreStatMapper;
import cn.iocoder.yudao.module.member.dal.mysql.BrandMemberVisitMapper;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * 到店统计：账单 PAID 时在结账的同一事务内调用（不走发件箱），统计与账单状态强一致，任一步失败整笔收款回滚。
 *
 * <p>幂等（同一账单只计一次）三层保证：
 * <ol>
 *     <li>账单 PAID 是条件更新（结账中且已付满），同一账单只会成功一次，只有成功的那次事务才调用这里；
 *     该条件更新持有账单行锁直到提交，同一账单不会有两个事务同时走到这里</li>
 *     <li>按 bill_id 查到店记录，已存在则不再累加（重放 / 补偿重跑）</li>
 *     <li>到店记录 (tenant_id, bill_id) 唯一键兜底</li>
 * </ol>
 * 同一会员不同账单并发结账时，在会员行（UPDATE 累加）上串行，分店统计行的"先更新、无则插入"因此不会并发插入。
 */
@Service
public class BrandMemberVisitService {

    @Resource
    private BrandMemberMapper memberMapper;
    @Resource
    private BrandMemberVisitMapper visitMapper;
    @Resource
    private BrandMemberStoreStatMapper storeStatMapper;
    @Resource
    private BrandMemberLevelService levelService;

    /**
     * 记一次到店（必须在结账事务内调用）。返回 true 表示本次计入；false 表示该账单已计过或会员不存在。
     */
    public boolean recordPaidBill(Long memberId, Long storeId, Long billId, LocalDate businessDate, long amount,
                                  String currency, LocalDateTime nowUtc) {
        if (memberId == null) {
            return false;
        }
        if (visitMapper.selectByBillId(billId) != null) {
            return false;
        }
        if (memberMapper.addVisit(memberId, Math.max(0, amount), currency, businessDate) != 1) {
            // 会员不存在（例如会话绑定了别的品牌的编号，已被租户隔离挡住）：不计
            return false;
        }
        BrandMemberVisitDO visit = new BrandMemberVisitDO();
        visit.setMemberId(memberId);
        visit.setBillId(billId);
        visit.setVisitStoreId(storeId);
        visit.setBusinessDate(businessDate);
        visit.setAmount(Math.max(0, amount));
        visit.setCurrency(currency);
        visit.setCreatedAtUtc(nowUtc);
        visitMapper.insert(visit);

        if (storeStatMapper.addVisit(memberId, storeId, Math.max(0, amount), businessDate) == 0) {
            BrandMemberStoreStatDO stat = new BrandMemberStoreStatDO();
            stat.setMemberId(memberId);
            stat.setVisitStoreId(storeId);
            stat.setVisitCount(1);
            stat.setTotalSpend(Math.max(0, amount));
            stat.setCurrency(currency);
            stat.setLastVisitDate(businessDate);
            storeStatMapper.insert(stat);
        }
        // 常用门店：到店次数最多，次数相同取最近到店
        List<BrandMemberStoreStatDO> stats = storeStatMapper.selectListByMember(memberId);
        Long favorite = stats.stream().max(Comparator.comparing(BrandMemberStoreStatDO::getVisitCount)
                        .thenComparing(BrandMemberStoreStatDO::getLastVisitDate, Comparator.nullsFirst(Comparator.naturalOrder())))
                .map(BrandMemberStoreStatDO::getVisitStoreId).orElse(storeId);
        BrandMemberDO member = memberMapper.selectById(memberId);
        if (!Objects.equals(member.getFavoriteStoreId(), favorite)) {
            memberMapper.updateFavoriteStore(memberId, favorite);
        }
        levelService.autoUpgrade(member);
        return true;
    }

}
