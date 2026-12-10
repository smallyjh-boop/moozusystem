package cn.iocoder.yudao.module.marketing.isolation;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.framework.test.core.ut.BaseDbUnitTest;
import cn.iocoder.yudao.module.marketing.controller.admin.vo.MktCouponPageItemVO;
import cn.iocoder.yudao.module.marketing.controller.admin.vo.MktCouponPageReqVO;
import cn.iocoder.yudao.module.marketing.dal.dataobject.*;
import cn.iocoder.yudao.module.marketing.dal.mysql.*;
import cn.iocoder.yudao.module.marketing.service.MktCouponService;
import cn.iocoder.yudao.module.member.controller.admin.vo.MemberOpenReqVO;
import cn.iocoder.yudao.module.member.service.BrandMemberService;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DuplicateKeyException;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.*;
import java.util.function.Supplier;

import static cn.iocoder.yudao.module.marketing.enums.MarketingErrorCodes.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 营销（H2 + 生产同款租户拦截器）：券模板 / 券 / 触达 / 退订 / 活动的跨品牌隔离（含手写条件更新）；
 * 并发发券不超总量、每人限领在并发下不超；同一张券并发核销只成功一次、只归还给核销它的账单；触达按去重周期唯一。
 */
@Import(MarketingTestConfiguration.class)
class MarketingCrossTenantTest extends BaseDbUnitTest {

    static final long A = 1L;
    static final long B = 2L;
    static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 10, 6, 0);

    @Resource
    private MktCouponService mktCouponService;
    @Resource
    private BrandMemberService memberService;
    @Resource
    private MktCouponTemplateMapper mktCouponTemplateMapper;
    @Resource
    private MktCouponMapper mktCouponMapper;
    @Resource
    private MktTouchMapper mktTouchMapper;
    @Resource
    private MktUnsubscribeMapper mktUnsubscribeMapper;
    @Resource
    private MktCampaignMapper mktCampaignMapper;
    @Resource
    private MktSegmentMapper mktSegmentMapper;
    @Resource
    private MktRechargeGrantMapper mktRechargeGrantMapper;

    private <T> T in(long tenant, Supplier<T> fn) {
        return TenantUtils.execute(tenant, fn::get);
    }

    private Long open(long tenant, String mobile) {
        MemberOpenReqVO req = new MemberOpenReqVO();
        req.setMobile(mobile);
        return in(tenant, () -> memberService.open(req, 11L).getMember().getId());
    }

    private MktCouponTemplateDO template(long tenant, String code, int quota, int perMember) {
        MktCouponService.TemplateSave t = new MktCouponService.TemplateSave();
        t.setCode(code);
        t.setName("券" + code);
        t.setCouponType(MktCouponTemplateDO.CASH);
        t.setFaceValue(1000L);
        t.setCurrency("CNY");
        t.setValidDays(7);
        t.setTotalQuota(quota);
        t.setPerMemberLimit(perMember);
        t.setClaimable(true);
        return in(tenant, () -> mktCouponService.saveTemplate(t));
    }

    private int concurrently(int n, java.util.function.IntFunction<Callable<Boolean>> task) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(Math.min(n, 8));
        List<Future<Boolean>> fs = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            fs.add(pool.submit(task.apply(i)));
        }
        int ok = 0;
        for (Future<Boolean> f : fs) {
            ok += f.get(60, TimeUnit.SECONDS) ? 1 : 0;
        }
        pool.shutdown();
        return ok;
    }

    @Test
    void concurrentIssueRespectsQuotaAndPerMemberLimit() throws Exception {
        Long m = open(A, "13900003001");
        MktCouponTemplateDO quota3 = template(A, "Q3", 3, 0);
        java.util.Queue<String> okKeys = new java.util.concurrent.ConcurrentLinkedQueue<>();   // 哪 3 个成功是随机的
        int ok = concurrently(10, i -> () -> {
            try {
                in(A, () -> mktCouponService.issue(quota3.getId(), m, MktCouponService.SOURCE_MANUAL, null, "q3-" + i, NOW));
                okKeys.add("q3-" + i);
                return true;
            } catch (ServiceException e) {
                assertEquals(COUPON_QUOTA_EXHAUSTED.getCode(), e.getCode());
                return false;
            }
        });
        assertEquals(3, ok);
        assertEquals(3, in(A, () -> mktCouponTemplateMapper.selectById(quota3.getId())).getIssuedCount());

        MktCouponTemplateDO limit1 = template(A, "L1", 0, 1);
        int claimed = concurrently(6, i -> () -> {
            try {
                in(A, () -> mktCouponService.claim(limit1.getId(), m, "c-" + i, NOW));
                return true;
            } catch (ServiceException e) {
                assertEquals(COUPON_MEMBER_LIMIT.getCode(), e.getCode());
                return false;
            }
        });
        assertEquals(1, claimed);
        assertEquals(1L, (long) in(A, () -> mktCouponMapper.countByTemplateAndMember(limit1.getId(), m)));
        // 限领失败的请求回滚了配额占用
        assertEquals(1, in(A, () -> mktCouponTemplateMapper.selectById(limit1.getId())).getIssuedCount());
        // 幂等：同一幂等键重放返回同一张
        String okKey = okKeys.peek();
        MktCouponDO c1 = in(A, () -> mktCouponService.issue(quota3.getId(), m, MktCouponService.SOURCE_MANUAL, null, okKey, NOW));
        MktCouponDO c2 = in(A, () -> mktCouponService.issue(quota3.getId(), m, MktCouponService.SOURCE_MANUAL, null, okKey, NOW));
        assertEquals(c1.getId(), c2.getId());
    }

    @Test
    void couponUseIsAtomicAndIsolated() throws Exception {
        Long ma = open(A, "13900003002");
        Long mb = open(B, "13900003002");
        MktCouponTemplateDO ta = template(A, "T", 0, 0);
        MktCouponTemplateDO tb = template(B, "T", 0, 0);
        MktCouponDO ca = in(A, () -> mktCouponService.issue(ta.getId(), ma, MktCouponService.SOURCE_MANUAL, null, "k", NOW));
        MktCouponDO cb = in(B, () -> mktCouponService.issue(tb.getId(), mb, MktCouponService.SOURCE_MANUAL, null, "k", NOW));
        assertNotEquals(ca.getId(), cb.getId());

        // 跨品牌：查不到、核销 / 归还 / 作废 / 过期都改不到
        assertNull(in(A, () -> mktCouponMapper.selectById(cb.getId())));
        assertNull(in(A, () -> mktCouponTemplateMapper.selectById(tb.getId())));
        assertEquals(0, in(A, () -> mktCouponMapper.use(cb.getId(), 1L, 11L, NOW, 100)));
        assertEquals(0, in(A, () -> mktCouponMapper.revoke(cb.getId())));
        assertEquals(0, in(A, () -> mktCouponMapper.expire(cb.getId(), NOW.plusDays(30))));
        assertEquals(0, in(A, () -> mktCouponTemplateMapper.takeQuota(tb.getId())));
        assertTrue(in(A, () -> mktCouponService.listByMember(mb)).isEmpty());
        assertEquals(MktCouponDO.UNUSED, in(B, () -> mktCouponMapper.selectById(cb.getId())).getStatus());

        // 同一张券在两张账单上并发核销：只有一个成功
        int ok = concurrently(2, i -> () -> in(A, () -> mktCouponMapper.use(ca.getId(), 100L + i, 11L, NOW, 1000)) == 1);
        assertEquals(1, ok);
        MktCouponDO used = in(A, () -> mktCouponMapper.selectById(ca.getId()));
        assertEquals(MktCouponDO.USED, used.getStatus());
        // 只归还给核销它的账单
        long other = used.getUsedBillId() == 100L ? 101L : 100L;
        assertEquals(0, in(A, () -> mktCouponMapper.release(ca.getId(), other)));
        assertEquals(1, in(A, () -> mktCouponMapper.release(ca.getId(), used.getUsedBillId())));
        assertEquals(MktCouponDO.UNUSED, in(A, () -> mktCouponMapper.selectById(ca.getId())).getStatus());
        // 过期后不能核销
        assertEquals(0, in(A, () -> mktCouponMapper.use(ca.getId(), 102L, 11L, NOW.plusDays(8), 1000)));
        assertEquals(1, in(A, () -> mktCouponService.expireDue(NOW.plusDays(8))));
        ServiceException e = assertThrows(ServiceException.class, () -> in(A, () -> {
            mktCouponService.revoke(ca.getId());
            return null;
        }));
        assertEquals(COUPON_NOT_USABLE.getCode(), e.getCode());
        // 品牌 B 的券不受 A 的过期任务影响
        assertEquals(MktCouponDO.UNUSED, in(B, () -> mktCouponMapper.selectById(cb.getId())).getStatus());
    }

    @Test
    void couponPageIsBrandWideAndIsolated() {
        Long ma = open(A, "13900003011");
        Long ma2 = open(A, "13900003012");
        Long mb = open(B, "13900003011");
        MktCouponTemplateDO ta = template(A, "P1", 0, 0);
        MktCouponTemplateDO ta2 = template(A, "P2", 0, 0);
        MktCouponTemplateDO tb = template(B, "P1", 0, 0);
        MktCouponDO c1 = in(A, () -> mktCouponService.issue(ta.getId(), ma, MktCouponService.SOURCE_MANUAL, null, "p-1", NOW));
        MktCouponDO c2 = in(A, () -> mktCouponService.issue(ta.getId(), ma2, MktCouponService.SOURCE_MANUAL, null, "p-2", NOW));
        MktCouponDO c3 = in(A, () -> mktCouponService.issue(ta2.getId(), ma, MktCouponService.SOURCE_MANUAL, null, "p-3", NOW));
        MktCouponDO cb = in(B, () -> mktCouponService.issue(tb.getId(), mb, MktCouponService.SOURCE_MANUAL, null, "p-1", NOW));
        assertEquals(1, in(A, () -> mktCouponMapper.use(c2.getId(), 500L, 12L, NOW, 1000)));
        in(A, () -> {
            mktCouponService.revoke(c3.getId());
            return null;
        });

        java.util.function.Function<MktCouponPageReqVO, List<Long>> pageA = req -> in(A, () -> mktCouponService.page(req, NOW))
                .getList().stream().map(MktCouponPageItemVO::getId).toList();
        // 全品牌：A 看到自己 3 张（新券在前），看不到 B 的
        assertEquals(List.of(c3.getId(), c2.getId(), c1.getId()), pageA.apply(new MktCouponPageReqVO()));
        assertEquals(List.of(cb.getId()), in(B, () -> mktCouponService.page(new MktCouponPageReqVO(), NOW)).getList()
                .stream().map(MktCouponPageItemVO::getId).toList());
        // 按模板 / 状态 / 会员 / 核销门店筛
        MktCouponPageReqVO byTemplate = new MktCouponPageReqVO();
        byTemplate.setTemplateId(ta.getId());
        assertEquals(List.of(c2.getId(), c1.getId()), pageA.apply(byTemplate));
        byTemplate.setStatus("used");
        assertEquals(List.of(c2.getId()), pageA.apply(byTemplate));
        MktCouponPageReqVO revoked = new MktCouponPageReqVO();
        revoked.setStatus(MktCouponDO.REVOKED);
        assertEquals(List.of(c3.getId()), pageA.apply(revoked));
        MktCouponPageReqVO byMember = new MktCouponPageReqVO();
        byMember.setMemberId(ma);
        assertEquals(List.of(c3.getId(), c1.getId()), pageA.apply(byMember));
        MktCouponPageReqVO byStore = new MktCouponPageReqVO();
        byStore.setUsedStoreId(12L);
        assertEquals(List.of(c2.getId()), pageA.apply(byStore));
        // 品牌 B 用 A 的模板编号 / 会员编号查：查不到
        MktCouponPageReqVO foreign = new MktCouponPageReqVO();
        foreign.setTemplateId(ta.getId());
        assertTrue(in(B, () -> mktCouponService.page(foreign, NOW)).getList().isEmpty());
        foreign.setTemplateId(null);
        foreign.setMemberId(ma);
        assertTrue(in(B, () -> mktCouponService.page(foreign, NOW)).getList().isEmpty());
        // 到期未跑过期任务的券：按"已过期"筛得到，按"未使用"筛不到；列表项带模板名、实际状态
        MktCouponPageReqVO expired = new MktCouponPageReqVO();
        expired.setStatus(MktCouponDO.EXPIRED);
        List<MktCouponPageItemVO> later = in(A, () -> mktCouponService.page(expired, NOW.plusDays(8))).getList();
        assertEquals(List.of(c1.getId()), later.stream().map(MktCouponPageItemVO::getId).toList());
        assertEquals(MktCouponDO.UNUSED, later.get(0).getStatus());
        assertEquals(MktCouponDO.EXPIRED, later.get(0).getEffectiveStatus());
        assertEquals("券P1", later.get(0).getTemplateName());
        MktCouponPageReqVO unused = new MktCouponPageReqVO();
        unused.setStatus(MktCouponDO.UNUSED);
        assertTrue(in(A, () -> mktCouponService.page(unused, NOW.plusDays(8))).getList().isEmpty());
        assertEquals(List.of(c1.getId()), in(A, () -> mktCouponService.page(unused, NOW)).getList()
                .stream().map(MktCouponPageItemVO::getId).toList());
        // 非法状态
        MktCouponPageReqVO bad = new MktCouponPageReqVO();
        bad.setStatus("WHATEVER");
        ServiceException e = assertThrows(ServiceException.class, () -> in(A, () -> mktCouponService.page(bad, NOW)));
        assertEquals(COUPON_STATUS_INVALID.getCode(), e.getCode());
    }

    @Test
    void touchesUnsubscribesAndCampaignsAreIsolated() {
        Long ma = open(A, "13900003003");
        MktCampaignDO camp = new MktCampaignDO();
        camp.setName("活动");
        camp.setCampaignType(MktCampaignDO.TYPE_COUPON_PUSH);
        camp.setStatus(MktCampaignDO.ACTIVE);
        camp.setSchedule(MktCampaignDO.ONCE);
        in(A, () -> mktCampaignMapper.insert(camp));
        MktSegmentDO seg = new MktSegmentDO();
        seg.setName("人群");
        seg.setConditions("{}");
        in(A, () -> mktSegmentMapper.insert(seg));
        MktTouchDO t = touch(camp.getId(), ma, "ONCE");
        in(A, () -> mktTouchMapper.insert(t));
        // 同一活动同一会员同一去重周期只能有一条
        assertThrows(DuplicateKeyException.class, () -> in(A, () -> mktTouchMapper.insert(touch(camp.getId(), ma, "ONCE"))));
        MktUnsubscribeDO u = new MktUnsubscribeDO();
        u.setMemberId(ma);
        u.setChannel("SMS");
        u.setCreatedAtUtc(NOW);
        in(A, () -> mktUnsubscribeMapper.insert(u));
        MktRechargeGrantDO g = new MktRechargeGrantDO();
        g.setMemberId(ma);
        g.setOccurredStoreId(11L);
        g.setPrincipal(100L);
        g.setBonus(0L);
        g.setSvLedgerId(1L);
        g.setIdempotencyKey("r1");
        g.setCreatedAtUtc(NOW);
        in(A, () -> mktRechargeGrantMapper.insert(g));

        // 品牌 B：全都看不到、改不到
        assertNull(in(B, () -> mktCampaignMapper.selectById(camp.getId())));
        assertNull(in(B, () -> mktSegmentMapper.selectById(seg.getId())));
        assertTrue(in(B, () -> mktTouchMapper.selectListByMember(ma)).isEmpty());
        assertNull(in(B, () -> mktTouchMapper.selectByDedup(camp.getId(), ma, "ONCE")));
        assertEquals(0, in(B, () -> mktTouchMapper.finishSend(t.getId(), MktTouchDO.SENT, "x", null)));
        assertEquals(0, in(B, () -> mktTouchMapper.convert(t.getId(), 1L, 11L, 100, NOW)));
        assertEquals(0L, (long) in(B, () -> mktTouchMapper.countSentSince(ma, NOW.minusDays(7))));
        assertTrue(in(B, () -> mktUnsubscribeMapper.selectListByMember(ma)).isEmpty());
        assertNull(in(B, () -> mktRechargeGrantMapper.selectByIdempotencyKey("r1")));
        assertEquals(0, in(B, () -> mktCampaignMapper.deleteById(camp.getId())));

        // 品牌 A：发送回写、转化只发生一次
        assertEquals(1, in(A, () -> mktTouchMapper.finishSend(t.getId(), MktTouchDO.SENT, "m1", null)));
        assertEquals(1L, (long) in(A, () -> mktTouchMapper.countSentSince(ma, NOW.minusDays(7))));
        assertEquals(1, in(A, () -> mktTouchMapper.selectAttributable(ma, NOW.minusDays(7), NOW.plusMinutes(1))).size());
        assertEquals(1, in(A, () -> mktTouchMapper.convert(t.getId(), 1L, 11L, 100, NOW)));
        assertEquals(0, in(A, () -> mktTouchMapper.convert(t.getId(), 2L, 11L, 100, NOW)));
        assertTrue(in(A, () -> mktTouchMapper.selectAttributable(ma, NOW.minusDays(7), NOW.plusMinutes(1))).isEmpty());
    }

    private static MktTouchDO touch(Long campaignId, Long memberId, String dedup) {
        MktTouchDO t = new MktTouchDO();
        t.setCampaignId(campaignId);
        t.setRunKey("ONCE");
        t.setMemberId(memberId);
        t.setChannel("SMS");
        t.setStatus(MktTouchDO.SENDING);
        t.setTouchedAtUtc(NOW);
        t.setDedupKey(dedup);
        return t;
    }

}
