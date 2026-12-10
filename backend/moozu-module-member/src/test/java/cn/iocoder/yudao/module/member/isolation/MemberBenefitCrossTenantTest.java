package cn.iocoder.yudao.module.member.isolation;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.framework.test.core.ut.BaseDbUnitTest;
import cn.iocoder.yudao.module.member.controller.admin.vo.MemberOpenReqVO;
import cn.iocoder.yudao.module.member.dal.dataobject.*;
import cn.iocoder.yudao.module.member.dal.mysql.*;
import cn.iocoder.yudao.module.member.service.BrandMemberCardService;
import cn.iocoder.yudao.module.member.service.BrandMemberPointsService;
import cn.iocoder.yudao.module.member.service.BrandMemberService;
import cn.iocoder.yudao.module.member.service.imports.BrandMemberImportService;
import jakarta.annotation.Resource;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.*;
import java.util.function.Supplier;

import static cn.iocoder.yudao.module.member.enums.MemberBenefitErrorCodes.*;
import static cn.iocoder.yudao.module.member.enums.MemberErrorCodes.MEMBER_NOT_EXISTS;
import static org.junit.jupiter.api.Assertions.*;

/**
 * 会员补全（H2 + 生产同款租户拦截器）：
 * 次卡 / 积分 / 导入的跨品牌隔离（查、改、条件扣减都碰不到别的品牌）；次数与积分的并发条件扣减不超扣；
 * 核销与流水幂等；退卡后不能核销；积分过期；导入预检 → 分批 → 失败行重试 → 完成（清除手机号密文）。
 */
@Import(MemberBenefitTestConfiguration.class)
class MemberBenefitCrossTenantTest extends BaseDbUnitTest {

    static final long A = 1L;
    static final long B = 2L;
    static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 10, 6, 0);
    static final LocalDate TODAY = LocalDate.of(2026, 12, 10);

    @Resource
    private BrandMemberService memberService;
    @Resource
    private BrandMemberCardService brandMemberCardService;
    @Resource
    private BrandMemberPointsService brandMemberPointsService;
    @Resource
    private BrandMemberImportService brandMemberImportService;
    @Resource
    private BrandMemberCardTypeMapper cardTypeMapper;
    @Resource
    private BrandMemberCardMapper cardMapper;
    @Resource
    private BrandMemberCardBalanceMapper cardBalanceMapper;
    @Resource
    private BrandMemberCardLedgerMapper cardLedgerMapper;
    @Resource
    private BrandMemberPointsAccountMapper pointsAccountMapper;
    @Resource
    private BrandMemberPointsLedgerMapper pointsLedgerMapper;
    @Resource
    private BrandMemberImportBatchMapper importBatchMapper;
    @Resource
    private BrandMemberImportRowMapper importRowMapper;
    @Resource
    private BrandMemberMapper memberMapper;
    @Resource
    private TransactionTemplate transactionTemplate;
    @Resource
    private MemberBenefitTestConfiguration.RecordingOpeningWriter recordingOpeningWriter;

    private Long open(long tenant, String mobile) {
        MemberOpenReqVO req = new MemberOpenReqVO();
        req.setMobile(mobile);
        req.setNickname("会员" + tenant);
        return TenantUtils.execute(tenant, () -> memberService.open(req, 11L).getMember().getId());
    }

    private <T> T in(long tenant, Supplier<T> fn) {
        return TenantUtils.execute(tenant, fn::get);
    }

    private BrandMemberCardTypeDO cardType(long tenant, int times) {
        BrandMemberCardService.Entry e = new BrandMemberCardService.Entry();
        e.setItems(List.of("足疗60分钟"));
        e.setTimes(times);
        BrandMemberCardService.CardTypeSave req = new BrandMemberCardService.CardTypeSave();
        req.setCode("FOOT");
        req.setName("足疗次卡");
        req.setEntries(List.of(e));
        req.setValidDays(30);
        req.setPrice(30000L);
        req.setCurrency("CNY");
        return in(tenant, () -> brandMemberCardService.saveType(req));
    }

    private BrandMemberCardDO sell(long tenant, Long memberId, BrandMemberCardTypeDO type, String key) {
        return in(tenant, () -> transactionTemplate.execute(s -> brandMemberCardService.createCardInTransaction(memberId, type,
                BrandMemberCardDO.SOURCE_PURCHASE, 11L, type.getPrice(), "CASH", "CASH", NOW.plusDays(30), null, key, NOW)));
    }

    private boolean redeemOnce(long tenant, Long cardId, Long memberId, String key) {
        try {
            in(tenant, () -> transactionTemplate.execute(s -> {
                BrandMemberCardService.Match m = brandMemberCardService.match(cardId, memberId, 11L, "足疗60分钟", 1, NOW);
                return brandMemberCardService.redeemInTransaction(m, 1, 900L, 901L, 12800, 11L, key, NOW);
            }));
            return true;
        } catch (ServiceException e) {
            assertTrue(e.getCode().equals(CARD_TIMES_NOT_ENOUGH.getCode()) || e.getCode().equals(CARD_NOT_ACTIVE.getCode()),
                    e.getMessage());
            return false;
        }
    }

    @Test
    void cardsAreIsolatedAndConcurrentRedeemNeverOverdraws() throws Exception {
        Long ma = open(A, "13800002001");
        Long mb = open(B, "13800002001");
        BrandMemberCardTypeDO ta = cardType(A, 5);
        BrandMemberCardTypeDO tb = cardType(B, 5);
        BrandMemberCardDO ca = sell(A, ma, ta, "sale-1");
        BrandMemberCardDO cb = sell(B, mb, tb, "sale-1");
        // 同一幂等键在两个品牌各自独立；重放返回同一张卡
        assertNotEquals(ca.getId(), cb.getId());
        assertEquals(ca.getId(), sell(A, ma, ta, "sale-1").getId());

        // 品牌 A 看不到、改不到品牌 B 的卡种 / 卡 / 次数池 / 流水
        assertNull(in(A, () -> cardTypeMapper.selectById(tb.getId())));
        assertNull(in(A, () -> cardMapper.selectById(cb.getId())));
        Long balanceB = in(B, () -> cardBalanceMapper.selectListByCard(cb.getId()).get(0).getId());
        assertTrue(in(A, () -> cardBalanceMapper.selectListByCard(cb.getId())).isEmpty());
        assertEquals(0, in(A, () -> cardBalanceMapper.deduct(balanceB, 1)));
        assertEquals(0, in(A, () -> cardBalanceMapper.clear(balanceB, 5)));
        assertEquals(0, in(A, () -> cardMapper.updateStatusIf(cb.getId(), "ACTIVE", "REFUNDED", NOW, 0)));
        assertTrue(in(A, () -> cardLedgerMapper.selectListByCard(cb.getId())).isEmpty());
        ServiceException e = assertThrows(ServiceException.class, () -> in(A, () -> brandMemberCardService.detail(cb.getId())));
        assertEquals(CARD_NOT_EXISTS.getCode(), e.getCode());
        // 别人的会员拿 A 的卡：查不到
        assertThrows(ServiceException.class, () -> in(A, () -> brandMemberCardService.match(ca.getId(), mb, 11L, "足疗60分钟", 1, NOW)));

        // 12 个线程并发核销 5 次卡：恰好 5 个成功，剩余 0，卡 USED_UP
        ExecutorService pool = Executors.newFixedThreadPool(8);
        List<Future<Boolean>> fs = new java.util.ArrayList<>();
        for (int i = 0; i < 12; i++) {
            String k = "redeem-" + i;
            fs.add(pool.submit(() -> redeemOnce(A, ca.getId(), ma, k)));
        }
        int ok = 0;
        for (Future<Boolean> f : fs) {
            ok += f.get(30, TimeUnit.SECONDS) ? 1 : 0;
        }
        pool.shutdown();
        assertEquals(5, ok);
        BrandMemberCardService.CardDetail d = in(A, () -> brandMemberCardService.detail(ca.getId()));
        assertEquals(0, d.getRemainingTimes());
        assertEquals(BrandMemberCardDO.USED_UP, d.getCard().getStatus());
        assertEquals(5, in(A, () -> cardLedgerMapper.selectListByCard(ca.getId())).stream()
                .filter(l -> BrandMemberCardLedgerDO.REDEEM.equals(l.getEntryType())).count());
        // 品牌 B 的卡不受影响
        assertEquals(5, in(B, () -> brandMemberCardService.detail(cb.getId())).getRemainingTimes());

        // 归还一次（幂等）：剩余 1、卡恢复 ACTIVE
        String redeemed = in(A, () -> cardLedgerMapper.selectListByCard(ca.getId())).stream()
                .filter(l -> BrandMemberCardLedgerDO.REDEEM.equals(l.getEntryType())).findFirst().orElseThrow().getIdempotencyKey();
        for (int i = 0; i < 2; i++) {
            in(A, () -> transactionTemplate.execute(s -> {
                brandMemberCardService.releaseInTransaction(redeemed, "release:" + redeemed, 11L, NOW);
                return null;
            }));
        }
        d = in(A, () -> brandMemberCardService.detail(ca.getId()));
        assertEquals(1, d.getRemainingTimes());
        assertEquals(BrandMemberCardDO.ACTIVE, d.getCard().getStatus());

        // 退卡：次数清零、超过实收被拒、之后不能核销
        assertThrows(ServiceException.class, () -> in(A, () -> transactionTemplate.execute(s ->
                brandMemberCardService.refundInTransaction(ca.getId(), 30001, "x", 11L, "refund-x", NOW))));
        in(A, () -> transactionTemplate.execute(s ->
                brandMemberCardService.refundInTransaction(ca.getId(), 6000, "顾客要求", 11L, "refund-1", NOW)));
        d = in(A, () -> brandMemberCardService.detail(ca.getId()));
        assertEquals(BrandMemberCardDO.REFUNDED, d.getCard().getStatus());
        assertEquals(0, d.getRemainingTimes());
        assertEquals(6000L, d.getCard().getRefundAmount());
        assertFalse(redeemOnce(A, ca.getId(), ma, "redeem-after-refund"));
    }

    @Test
    void pointsAreIsolatedAndConcurrentUseNeverOverdraws() throws Exception {
        Long ma = open(A, "13800002002");
        Long mb = open(B, "13800002002");
        for (int i = 0; i < 2; i++) {
            in(A, () -> transactionTemplate.execute(s -> brandMemberPointsService.earnInTransaction(ma, 100,
                    BrandMemberPointsLedgerDO.EARN, "BILL", 1L, 11L, "pts", 1L, null, TODAY.plusDays(30), "earn:bill:1", NOW)));
        }
        assertEquals(100L, in(A, () -> brandMemberPointsService.summary(ma, TODAY)).getBalance());
        assertEquals(1, in(A, () -> brandMemberPointsService.ledger(ma)).size());
        // 品牌 B：同一个人是另一个会员，积分为 0；A 的会员在 B 里不存在
        assertEquals(0L, in(B, () -> brandMemberPointsService.summary(mb, TODAY)).getBalance());
        ServiceException e = assertThrows(ServiceException.class, () -> in(B, () -> transactionTemplate.execute(s ->
                brandMemberPointsService.useInTransaction(ma, 1, BrandMemberPointsLedgerDO.REDEEM, "BILL", 2L, 21L, null,
                        "redeem:b", TODAY, NOW))));
        assertEquals(MEMBER_NOT_EXISTS.getCode(), e.getCode());
        Long accountA = in(A, () -> pointsAccountMapper.selectByMember(ma)).getId();
        assertEquals(0, in(B, () -> pointsAccountMapper.use(accountA, 1)));
        assertTrue(in(B, () -> pointsLedgerMapper.selectListByMember(ma)).isEmpty());

        // 10 个线程各用 15：恰好 6 个成功，余额 10
        ExecutorService pool = Executors.newFixedThreadPool(8);
        List<Future<Boolean>> fs = new java.util.ArrayList<>();
        for (int i = 0; i < 10; i++) {
            String k = "redeem:" + i;
            fs.add(pool.submit(() -> {
                try {
                    in(A, () -> transactionTemplate.execute(s -> brandMemberPointsService.useInTransaction(ma, 15,
                            BrandMemberPointsLedgerDO.REDEEM, "BILL", 2L, 11L, null, k, TODAY, NOW)));
                    return true;
                } catch (ServiceException ex) {
                    assertEquals(POINTS_NOT_ENOUGH.getCode(), ex.getCode());
                    return false;
                }
            }));
        }
        int ok = 0;
        String okKey = null;   // 哪几个成功是随机的：归还时要用一笔确实成功的扣减
        for (int i = 0; i < fs.size(); i++) {
            if (fs.get(i).get(30, TimeUnit.SECONDS)) {
                ok++;
                okKey = okKey == null ? "redeem:" + i : okKey;
            }
        }
        pool.shutdown();
        assertEquals(6, ok);
        BrandMemberPointsService.Summary s = in(A, () -> brandMemberPointsService.summary(ma, TODAY));
        assertEquals(10L, s.getBalance());
        assertEquals(10L, s.getAvailable());
        assertEquals(90L, s.getTotalUsed());

        // 归还一笔（幂等），再到期清零
        String releaseKey = okKey;
        for (int i = 0; i < 2; i++) {
            in(A, () -> transactionTemplate.execute(st -> {
                brandMemberPointsService.releaseInTransaction(releaseKey, "release:" + releaseKey, 11L, TODAY, NOW);
                return null;
            }));
        }
        assertEquals(25L, in(A, () -> brandMemberPointsService.summary(ma, TODAY)).getBalance());
        long expired = in(A, () -> brandMemberPointsService.expireDue(TODAY.plusDays(31), NOW.plusDays(31)));
        assertEquals(25L, expired);
        s = in(A, () -> brandMemberPointsService.summary(ma, TODAY.plusDays(31)));
        assertEquals(0L, s.getBalance());
        assertEquals(25L, s.getTotalExpired());
        assertEquals(0L, (long) in(A, () -> brandMemberPointsService.expireDue(TODAY.plusDays(31), NOW.plusDays(31))));
    }

    @Test
    void importPrecheckResumeAndRetry() {
        open(A, "13800002003"); // 已是品牌 A 会员
        in(A, () -> {
            cardType(A, 10);
            return null;
        });
        String csv = "手机号,姓名,储值余额,赠送余额,次卡卡种,次卡剩余次数,积分\n"
                + "13800002004,甲,100.50,20,FOOT,3,50\n"
                + "13800002005,乙,999.99,,,,\n"
                + "13800002006,丙,,,,,\n"
                + "13800002004,重复,,,,,\n"
                + "13800002003,已存在,,,,,\n"
                + "1380000,错号,,,,,\n";
        BrandMemberImportService.Report rep = in(A, () -> brandMemberImportService.precheck("old.csv",
                csv.getBytes(StandardCharsets.UTF_8), 11L, "CNY", ZoneId.of("Asia/Shanghai"), 9L, NOW));
        BrandMemberImportBatchDO batch = rep.getBatch();
        assertEquals(6, batch.getTotalRows());
        assertEquals(3, batch.getValidRows());
        assertEquals(1, batch.getDuplicateRows());
        assertEquals(1, batch.getExistingRows());
        assertEquals(1, batch.getErrorRows());
        assertEquals(10050L + 99999L, batch.getTotalPrincipal());
        // 预检不建会员；品牌 B 看不到批次和行
        assertNull(in(A, () -> memberService.findByMobile("86", "13800002004")));
        assertNull(in(B, () -> importBatchMapper.selectById(batch.getId())));
        assertTrue(in(B, () -> importRowMapper.selectListByBatch(batch.getId(), null)).isEmpty());
        assertEquals(0, in(B, () -> importRowMapper.claim(rep.getProblems().get(0).getId())));

        in(A, () -> brandMemberImportService.confirm(batch.getId(), 9L, NOW));
        // 第一批 1 行（甲）；然后储值服务"故障"：乙失败（整行回滚），丙成功
        BrandMemberImportBatchDO r1 = in(A, () -> brandMemberImportService.run(batch.getId(), 1, 11L, NOW));
        assertEquals(1, r1.getImportedRows());
        recordingOpeningWriter.failing.set(true);
        BrandMemberImportBatchDO r2 = in(A, () -> brandMemberImportService.run(batch.getId(), 100, 11L, NOW));
        assertEquals(BrandMemberImportBatchDO.IMPORTING, r2.getStatus());
        assertEquals(2, r2.getImportedRows());
        assertEquals(1, r2.getFailedRows());
        assertNull(in(A, () -> memberService.findByMobile("86", "13800002005")), "失败行整体回滚，不留下会员");
        // 恢复后重试失败行 → 完成，密文清除
        recordingOpeningWriter.failing.set(false);
        in(A, () -> brandMemberImportService.retryFailed(batch.getId()));
        BrandMemberImportBatchDO r3 = in(A, () -> brandMemberImportService.run(batch.getId(), 100, 11L, NOW));
        assertEquals(BrandMemberImportBatchDO.DONE, r3.getStatus());
        assertEquals(3, r3.getImportedRows());
        assertTrue(in(A, () -> importRowMapper.selectListByBatch(batch.getId(), null)).stream()
                .allMatch(r -> r.getMobileCipher() == null));
        assertEquals(2, recordingOpeningWriter.calls.size());
        assertTrue(recordingOpeningWriter.calls.stream().anyMatch(c -> c.contains(":10050:2000:")));

        BrandMemberDO imported = in(A, () -> memberService.findByMobile("86", "13800002004"));
        assertEquals("MIGRATION", imported.getSource());
        assertEquals(11L, imported.getHomeStoreId());
        assertEquals(3, in(A, () -> brandMemberCardService.listByMember(imported.getId())).get(0).getRemainingTimes());
        assertEquals(50L, in(A, () -> brandMemberPointsService.summary(imported.getId(), TODAY)).getBalance());
        // 品牌 B 没有这个会员
        assertNull(in(B, () -> memberService.findByMobile("86", "13800002004")));
        assertNull(in(B, () -> memberMapper.selectById(imported.getId())));
        // 再次运行：批次已完成
        ServiceException e = assertThrows(ServiceException.class,
                () -> in(A, () -> brandMemberImportService.run(batch.getId(), 10, 11L, NOW)));
        assertEquals(IMPORT_BATCH_STATUS.getCode(), e.getCode());
    }

}
