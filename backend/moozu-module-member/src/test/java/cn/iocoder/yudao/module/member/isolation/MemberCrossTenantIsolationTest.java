package cn.iocoder.yudao.module.member.isolation;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.framework.test.core.ut.BaseDbUnitTest;
import cn.iocoder.yudao.module.member.controller.admin.vo.MemberOpenReqVO;
import cn.iocoder.yudao.module.member.controller.admin.vo.MemberPageReqVO;
import cn.iocoder.yudao.module.member.controller.admin.vo.MemberRespVO;
import cn.iocoder.yudao.module.member.dal.dataobject.BrandMemberDO;
import cn.iocoder.yudao.module.member.dal.mysql.*;
import cn.iocoder.yudao.module.member.service.BrandMemberLevelService;
import cn.iocoder.yudao.module.member.service.BrandMemberService;
import cn.iocoder.yudao.module.member.service.BrandMemberVisitService;
import cn.iocoder.yudao.module.store.dal.dataobject.AccountLinkDO;
import cn.iocoder.yudao.module.store.dal.mysql.AccountLinkMapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.*;

import static cn.iocoder.yudao.module.member.enums.MemberErrorCodes.MEMBER_NOT_EXISTS;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 会员跨品牌隔离（H2 + 生产同款租户拦截器）：同一手机号在两个品牌各有一份档案，品牌 A 查不到、改不到、标不到品牌 B 的会员；
 * 并发开卡只建一份；到店统计同一账单只计一次；审计按品牌隔离；没有租户上下文直接报错。
 */
@Import(MemberIsolationTestConfiguration.class)
class MemberCrossTenantIsolationTest extends BaseDbUnitTest {

    static final long A = 1L;
    static final long B = 2L;
    static final String MOBILE = "13800001111";

    @Resource
    private BrandMemberService memberService;
    @Resource
    private BrandMemberVisitService visitService;
    @Resource
    private BrandMemberLevelService levelService;
    @Resource
    private BrandMemberMapper memberMapper;
    @Resource
    private BrandMemberTagMapper tagMapper;
    @Resource
    private BrandMemberVisitMapper visitMapper;
    @Resource
    private BrandMemberStoreStatMapper storeStatMapper;
    @Resource
    private BrandMemberPiiAuditMapper auditMapper;
    @Resource
    private AccountLinkMapper accountLinkMapper;

    private Long open(long tenant, String mobile, long store) {
        MemberOpenReqVO req = new MemberOpenReqVO();
        req.setMobile(mobile);
        req.setNickname("会员" + tenant);
        req.setBirthday("02-29");
        return TenantUtils.execute(tenant, () -> memberService.open(req, store).getMember().getId());
    }

    private BrandMemberDO raw(long tenant, Long id) {
        return TenantUtils.execute(tenant, () -> memberMapper.selectById(id));
    }

    @Test
    void sameMobileIsTwoIndependentMembersAcrossBrands() {
        Long a = open(A, MOBILE, 11L);
        Long b = open(B, MOBILE, 21L);
        assertNotEquals(a, b);
        // 同一全局账号，两个品牌各一份档案
        assertEquals(raw(A, a).getAccountId(), raw(B, b).getAccountId());
        // 全局账号关联到两个品牌
        List<AccountLinkDO> links = accountLinkMapper.selectList(AccountLinkDO::getAccountId, raw(A, a).getAccountId());
        assertEquals(2, links.size());

        // A 查不到 B
        assertNull(raw(A, b));
        assertNull(raw(B, a));
        assertEquals(1, TenantUtils.execute(A, () -> memberMapper.selectList()).size());
        assertEquals(a, TenantUtils.execute(A, () -> memberService.findByMobile("86", MOBILE)).getId());
        assertEquals(b, TenantUtils.execute(B, () -> memberService.findByMobile("86", MOBILE)).getId());
        MemberPageReqVO page = new MemberPageReqVO();
        page.setMobile(MOBILE);
        PageResult<MemberRespVO> pa = TenantUtils.execute(A, () -> memberService.page(page));
        assertEquals(1L, pa.getTotal());
        assertEquals(a, pa.getList().get(0).getId());
        assertEquals("138****1111", pa.getList().get(0).getMobileMasked());
        assertEquals("02-29", pa.getList().get(0).getBirthday());

        // A 改不到、删不到、标不到 B
        BrandMemberDO hijack = new BrandMemberDO();
        hijack.setId(b);
        hijack.setNickname("被改了");
        assertEquals(0, TenantUtils.execute(A, () -> memberMapper.updateById(hijack)));
        assertEquals(0, TenantUtils.execute(A, () -> memberMapper.update(null, new LambdaUpdateWrapper<BrandMemberDO>()
                .set(BrandMemberDO::getNickname, "批量改").eq(BrandMemberDO::getId, b))));
        assertEquals(0, TenantUtils.execute(A, () -> memberMapper.updateLevel(b, "X")));
        assertEquals(0, TenantUtils.execute(A, () -> memberMapper.addVisit(b, 100, "CNY", LocalDate.now())));
        assertEquals(0, TenantUtils.execute(A, () -> memberMapper.deleteById(b)));
        assertEquals("会员2", raw(B, b).getNickname());
        ServiceException e = assertThrows(ServiceException.class,
                () -> TenantUtils.execute(A, () -> memberService.updateTags(b, List.of("VIP"), null)));
        assertEquals(MEMBER_NOT_EXISTS.getCode(), e.getCode());
        assertThrows(ServiceException.class, () -> TenantUtils.execute(A, () -> memberService.detail(b)));
        assertThrows(ServiceException.class, () -> TenantUtils.execute(A,
                () -> memberService.viewMobile(b, "核对", 1L, "127.0.0.1", Instant.now())));

        // 标签筛选不串品牌
        TenantUtils.execute(B, () -> memberService.updateTags(b, List.of("VIP", "夜场常客"), null));
        MemberPageReqVO byTag = new MemberPageReqVO();
        byTag.setTag("VIP");
        assertEquals(0L, TenantUtils.execute(A, () -> memberService.page(byTag)).getTotal());
        assertEquals(1L, TenantUtils.execute(B, () -> memberService.page(byTag)).getTotal());
        assertTrue(TenantUtils.execute(A, () -> tagMapper.selectList()).isEmpty());
        assertEquals(0, TenantUtils.execute(A, () -> tagMapper.deleteTag(b, "VIP")));
        assertEquals(2, TenantUtils.execute(B, () -> tagMapper.selectListByMember(b)).size());

        // 明文查看审计按品牌隔离
        String plain = TenantUtils.execute(B, () -> memberService.viewMobile(b, "回访核对", 9L, "10.0.0.1", Instant.now()));
        assertEquals("86-" + MOBILE, plain);
        assertEquals(1, TenantUtils.execute(B, () -> memberService.listAudits(b)).size());
        assertTrue(TenantUtils.execute(A, () -> auditMapper.selectList()).isEmpty());
    }

    private Long openNamed(long tenant, String mobile, String nickname) {
        MemberOpenReqVO req = new MemberOpenReqVO();
        req.setMobile(mobile);
        req.setNickname(nickname);
        return TenantUtils.execute(tenant, () -> memberService.open(req, 11L).getMember().getId());
    }

    private List<Long> byNickname(long tenant, String nickname, String mobile) {
        MemberPageReqVO page = new MemberPageReqVO();
        page.setNickname(nickname);
        page.setMobile(mobile);
        return TenantUtils.execute(tenant, () -> memberService.page(page)).getList().stream().map(MemberRespVO::getId).toList();
    }

    @Test
    void nicknameSearchIsFuzzyIsolatedAndMasked() {
        Long a1 = openNamed(A, "13800002222", "张小明");
        Long a2 = openNamed(A, "13800003333", "小明_VIP");
        Long a3 = openNamed(A, "13800004444", "100%老客");
        Long b1 = openNamed(B, "13800002222", "张小明");

        // 包含匹配（新号在前）
        assertEquals(List.of(a2, a1), byNickname(A, "小明", null));
        assertEquals(List.of(b1), byNickname(B, "小明", null));
        // 通配符按普通字符：_ 不匹配任意一个字，% 不匹配任意串
        assertEquals(List.of(a2), byNickname(A, "明_V", null));
        assertEquals(List.of(), byNickname(A, "张_明", null));
        assertEquals(List.of(a3), byNickname(A, "0%老", null));
        assertEquals(List.of(a3), byNickname(A, "%", null));
        // 与手机号精确查取交集
        assertEquals(List.of(a1), byNickname(A, "小明", "13800002222"));
        assertEquals(List.of(), byNickname(A, "老客", "13800002222"));
        // 昵称查询只返回脱敏手机号，不含明文
        MemberPageReqVO page = new MemberPageReqVO();
        page.setNickname("小明");
        List<MemberRespVO> list = TenantUtils.execute(A, () -> memberService.page(page)).getList();
        assertEquals(2, list.size());
        for (MemberRespVO vo : list) {
            assertNotNull(vo.getMobileMasked());
            assertTrue(vo.getMobileMasked().contains("****"), vo.getMobileMasked());
            assertFalse(cn.iocoder.yudao.framework.common.util.json.JsonUtils.toJsonString(vo).contains("13800002222"));
            assertFalse(cn.iocoder.yudao.framework.common.util.json.JsonUtils.toJsonString(vo).contains("13800003333"));
        }
        // 品牌 B 查不到品牌 A 的独有昵称
        assertEquals(List.of(), byNickname(B, "VIP", null));
        assertEquals(List.of(), byNickname(B, "老客", null));
    }

    @Test
    void concurrentOpenCreatesOneMember() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<Long>> futures = new java.util.ArrayList<>();
            CountDownLatch start = new CountDownLatch(1);
            for (int i = 0; i < 8; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return open(A, "13900002222", 11L);
                }));
            }
            start.countDown();
            java.util.Set<Long> ids = new java.util.HashSet<>();
            for (Future<Long> f : futures) {
                ids.add(f.get(30, TimeUnit.SECONDS));
            }
            assertEquals(1, ids.size());
            assertEquals(1, TenantUtils.execute(A, () -> memberMapper.selectList()).size());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void visitIsCountedOncePerBillAndIsolated() {
        Long a = open(A, MOBILE, 11L);
        Long b = open(B, MOBILE, 21L);
        BrandMemberLevelService.SaveReq gold = new BrandMemberLevelService.SaveReq();
        gold.setLevelCode("GOLD");
        gold.setName("金卡");
        gold.setLevelRank(20);
        gold.setThresholdSpend(1000L);
        gold.setCurrency("CNY");
        gold.setDiscountBps(8800);
        TenantUtils.execute(A, () -> levelService.save(gold));

        LocalDate d1 = LocalDate.of(2026, 12, 1);
        LocalDate d2 = LocalDate.of(2026, 12, 2);
        LocalDateTime now = LocalDateTime.of(2026, 12, 2, 12, 0);
        assertTrue(TenantUtils.execute(A, () -> visitService.recordPaidBill(a, 11L, 1001L, d1, 600, "CNY", now)));
        // 同一账单重放：不重复计
        assertFalse(TenantUtils.execute(A, () -> visitService.recordPaidBill(a, 11L, 1001L, d1, 600, "CNY", now)));
        assertTrue(TenantUtils.execute(A, () -> visitService.recordPaidBill(a, 12L, 1002L, d2, 500, "CNY", now)));
        assertTrue(TenantUtils.execute(A, () -> visitService.recordPaidBill(a, 12L, 1003L, d1, 0, "CNY", now)));
        // 品牌 A 的上下文里给品牌 B 的会员记到店：会员行更新 0 行，不计
        assertFalse(TenantUtils.execute(A, () -> visitService.recordPaidBill(b, 11L, 1004L, d1, 999, "CNY", now)));

        BrandMemberDO ma = raw(A, a);
        assertEquals(3, ma.getVisitCount());
        assertEquals(1100L, ma.getTotalSpend());
        assertEquals("CNY", ma.getSpendCurrency());
        assertEquals(d2, ma.getLastVisitDate());
        assertEquals(12L, ma.getFavoriteStoreId());
        assertEquals("GOLD", ma.getLevelCode(), "累计消费达到门槛自动升级");
        assertEquals(3, TenantUtils.execute(A, () -> visitMapper.selectList()).size());
        assertEquals(2, TenantUtils.execute(A, () -> storeStatMapper.selectListByMember(a)).size());

        BrandMemberDO mb = raw(B, b);
        assertEquals(0, mb.getVisitCount());
        assertNull(mb.getLevelCode());
        assertTrue(TenantUtils.execute(B, () -> visitMapper.selectList()).isEmpty());
        assertTrue(TenantUtils.execute(B, () -> storeStatMapper.selectList()).isEmpty());
    }

    @Test
    void noTenantContextFailsClosed() {
        assertThrows(Exception.class, () -> memberMapper.selectList());
        assertThrows(Exception.class, () -> memberMapper.selectByAccountId(1L));
        assertThrows(Exception.class, () -> visitMapper.selectByBillId(1L));
    }

}
