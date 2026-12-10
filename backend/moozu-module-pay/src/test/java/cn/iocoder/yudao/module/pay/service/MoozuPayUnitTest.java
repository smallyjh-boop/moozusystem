package cn.iocoder.yudao.module.pay.service;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.module.pay.channel.MoozuChannelModels.*;
import cn.iocoder.yudao.module.pay.channel.mock.MockGrouponClient;
import cn.iocoder.yudao.module.pay.channel.mock.MockPayChannelClient;
import cn.iocoder.yudao.module.pay.channel.mock.MockPayPlatform;
import cn.iocoder.yudao.module.pay.framework.MoozuPayProperties;
import cn.iocoder.yudao.module.pay.framework.MoozuPaySecretCrypto;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static cn.iocoder.yudao.module.pay.enums.MoozuPayErrorCodes.PAY_NOTIFY_BAD_SIGN;
import static org.junit.jupiter.api.Assertions.*;

/** 纯逻辑：小票模板、金额格式、储值退款拆分、商户密钥加密、模拟通道（验签、幂等、分账后退款、团购撤销、对账单） */
class MoozuPayUnitTest {

    @Test
    void receiptTemplateRendersAndAligns() {
        String tpl = "${storeName}\n${line}\n${items}\n合计：${amountDue}\n${unknownList}";
        assertEquals(List.of("unknownList"), MoozuReceiptTemplate.unknownVars(tpl));
        List<String> lines = MoozuReceiptTemplate.render("${storeName}\n${line}\n${items}\n合计：${amountDue}",
                Map.of("storeName", "沐足一号店", "amountDue", "128.00"),
                Map.of("items", List.of(new MoozuReceiptTemplate.Row("青岛啤酒 x2", "24.00"))));
        assertEquals("沐足一号店", lines.get(0));
        assertEquals("-".repeat(32), lines.get(1));
        assertEquals(32, MoozuReceiptTemplate.width(lines.get(2)), "中文按 2 列对齐到 32 列");
        assertTrue(lines.get(2).startsWith("青岛啤酒 x2") && lines.get(2).endsWith("24.00"));
        assertEquals("合计：128.00", lines.get(3));
        for (String type : MoozuReceiptTemplate.TYPES) {
            assertTrue(MoozuReceiptTemplate.unknownVars(MoozuReceiptTemplate.defaultTemplate(type)).isEmpty(), type);
        }
    }

    @Test
    void moneyUsesCurrencyMinorUnits() {
        assertEquals("128.00", MoozuReceiptTemplate.money(12800, "CNY"));
        assertEquals("-0.05", MoozuReceiptTemplate.money(-5, "CNY"));
        assertEquals("12800", MoozuReceiptTemplate.money(12800, "JPY"));
        assertEquals("12800", MoozuReceiptTemplate.money(12800, "VND"));
    }

    @Test
    void storedValueRefundSplitFollowsOriginalConsume() {
        // 原消费 本金 800 + 赠送 200；退 500 → 赠送 100、本金 400
        assertArrayEquals(new long[]{400, 100}, MoozuPayRefundService.split(800, 200, 0, 0, 500));
        // 再退剩余全部 → 精确退回原拆分剩余
        assertArrayEquals(new long[]{400, 100}, MoozuPayRefundService.split(800, 200, 400, 100, 500));
        // 赠送金向下取整
        assertArrayEquals(new long[]{3, 0}, MoozuPayRefundService.split(7, 2, 0, 0, 3));
        // 纯本金
        assertArrayEquals(new long[]{50, 0}, MoozuPayRefundService.split(100, 0, 0, 0, 50));
    }

    @Test
    void merchantSecretEncryptedWithAadBinding() {
        MoozuPaySecretCrypto crypto = new MoozuPaySecretCrypto();
        MoozuPayProperties props = new MoozuPayProperties();
        props.setSecretKey("nnOmFnnIWWtHmiFPaiUinFpcGjzNHs0x+0eN3RKnLcQ=");
        ReflectionTestUtils.setField(crypto, "moozuPayProperties", props);
        String c1 = crypto.encrypt("api-key-123456", "1|WECHAT|190001");
        String c2 = crypto.encrypt("api-key-123456", "1|WECHAT|190001");
        assertNotEquals(c1, c2, "随机 IV");
        assertFalse(c1.contains("api-key"));
        assertEquals("api-key-123456", crypto.decrypt(c1, "1|WECHAT|190001"));
        assertThrows(IllegalStateException.class, () -> crypto.decrypt(c1, "2|WECHAT|190001"), "挪到别的租户解不开");
        props.setSecretKey(null);
        assertThrows(ServiceException.class, () -> crypto.encrypt("x", "a"));
    }

    @Test
    void mockChannelSignatureIdempotencyAndRefundAfterShare() {
        MockPayPlatform p = new MockPayPlatform();
        MockPayChannelClient wx = new MockPayChannelClient("WECHAT", p);
        MerchantCredential m = new MerchantCredential("WECHAT", "190001", null, "sec");
        LocalDate day = LocalDate.of(2026, 12, 10);
        CreateResult r = wx.create(m, new CreateRequest("MP1", "NATIVE", 1000, "CNY", "x", null, "u", day));
        assertEquals("PAYING", r.status());
        assertNotNull(r.codeUrl());
        assertEquals(r.channelTradeNo(), wx.create(m, new CreateRequest("MP1", "NATIVE", 1000, "CNY", "x", null, "u", day))
                .channelTradeNo(), "同一订单号重复下单幂等");
        assertTrue(p.markPaid("WECHAT", "190001", "MP1"));
        String body = p.notifyBody("WECHAT", "190001", "MP1");
        assertEquals("MP1", wx.peekOrderNo(body));
        NotifyResult n = wx.verifyNotify(m, Map.of("x-mock-signature", MockPayPlatform.sign("sec", body)), body);
        assertEquals(1000, n.amount());
        ServiceException bad = assertThrows(ServiceException.class,
                () -> wx.verifyNotify(m, Map.of(MockPayPlatform.SIGN_HEADER, MockPayPlatform.sign("other", body)), body));
        assertEquals(PAY_NOTIFY_BAD_SIGN.getCode(), bad.getCode());
        MerchantCredential other = new MerchantCredential("WECHAT", "190002", null, "sec");
        assertThrows(ServiceException.class, () -> wx.verifyNotify(other,
                Map.of(MockPayPlatform.SIGN_HEADER, MockPayPlatform.sign("sec", body)), body), "子商户不符");
        assertFalse(wx.close(m, "MP1"), "已支付不能关单");
        // 分账 300 后退 800 失败，回退分账后成功；同一退款单号重试幂等
        wx.profitShare(m, "MP1", "PS1", List.of(new ProfitShareReceiver("r", 300, null)));
        assertEquals("FAILED", wx.refund(m, new RefundRequest("MP1", "RF1", 800, 1000, "x")).status());
        wx.profitShareReturn(m, "MP1", "PS1", 300);
        assertEquals("SUCCESS", wx.refund(m, new RefundRequest("MP1", "RF1", 800, 1000, "x")).status());
        assertEquals("SUCCESS", wx.refund(m, new RefundRequest("MP1", "RF1", 800, 1000, "x")).status());
        assertEquals("FAILED", wx.refund(m, new RefundRequest("MP1", "RF2", 300, 1000, "x")).status(), "超退");
        List<StatementLine> st = wx.statement(m, day);
        assertEquals(2, st.size());
        assertEquals("PAY", st.get(0).type());
        assertEquals("REFUND", st.get(1).type());
        // 被扫
        assertEquals("SUCCESS", wx.create(m, new CreateRequest("MP2", "MICROPAY", 10, "CNY", "x", "1345", "u", day)).status());
        assertEquals("PAYING", wx.create(m, new CreateRequest("MP3", "MICROPAY", 10, "CNY", "x", "wait1", "u", day)).status());
        assertEquals("FAILED", wx.create(m, new CreateRequest("MP4", "MICROPAY", 10, "CNY", "x", "fail1", "u", day)).status());
    }

    @Test
    void mockGrouponRedeemCancelAndStatement() {
        MockPayPlatform p = new MockPayPlatform();
        MockGrouponClient mt = new MockGrouponClient("MEITUAN", p);
        MerchantCredential m = new MerchantCredential("MEITUAN", "poi1", null, null);
        LocalDate day = LocalDate.of(2026, 12, 10);
        List<String> codes = p.issueCoupons("MEITUAN", "poi1", "双人足疗套餐", 19800, 2);
        assertEquals("VALID", mt.prepare(m, codes.get(0)).status());
        assertEquals("NOT_FOUND", mt.prepare(new MerchantCredential("MEITUAN", "poi2", null, null), codes.get(0)).status(),
                "别的门店（poi）查不到");
        RedeemResult r1 = mt.redeem(m, codes.get(0), "req1", day);
        assertTrue(r1.success());
        assertEquals(r1.verifyId(), mt.redeem(m, codes.get(0), "req1", day).verifyId(), "同一请求重试幂等");
        assertFalse(mt.redeem(m, codes.get(0), "req2", day).success(), "已使用");
        mt.cancel(m, codes.get(0), r1.verifyId());
        assertEquals("VALID", mt.prepare(m, codes.get(0)).status(), "撤销后券恢复可用");
        assertThrows(ServiceException.class, () -> mt.cancel(m, codes.get(0), r1.verifyId()), "不能重复撤销");
        assertTrue(p.redeem("MEITUAN", "poi1", codes.get(1), null, day, true).success());
        List<StatementLine> st = mt.statement(m, day);
        assertEquals(3, st.size(), "核销 + 撤销 + 平台侧另行核销");
    }

}
