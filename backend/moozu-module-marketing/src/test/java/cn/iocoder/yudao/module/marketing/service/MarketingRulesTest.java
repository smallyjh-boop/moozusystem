package cn.iocoder.yudao.module.marketing.service;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.module.marketing.dal.dataobject.MktCampaignDO;
import cn.iocoder.yudao.module.marketing.dal.dataobject.MktCouponDO;
import cn.iocoder.yudao.module.marketing.dal.dataobject.MktCouponTemplateDO;
import cn.iocoder.yudao.module.marketing.dal.mysql.MktCouponTemplateMapper;
import cn.iocoder.yudao.module.member.dal.dataobject.BrandMemberDO;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDate;
import java.time.LocalDateTime;

import static cn.iocoder.yudao.module.marketing.enums.MarketingErrorCodes.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 营销纯规则：去重周期（生日跨年、沉睡按最近到店）、消息模板渲染、优惠券抵扣额（立减 / 折扣封顶 / 门槛 / 门店 / 过期） */
class MarketingRulesTest {

    private static MktCampaignDO campaign(String type) {
        MktCampaignDO c = new MktCampaignDO();
        c.setCampaignType(type);
        return c;
    }

    private static BrandMemberDO member(int month, int day, LocalDate lastVisit) {
        BrandMemberDO m = new BrandMemberDO();
        m.setBirthdayMonth(month);
        m.setBirthdayDay(day);
        m.setLastVisitDate(lastVisit);
        return m;
    }

    @Test
    void dedupKeys() {
        LocalDate dec30 = LocalDate.of(2026, 12, 30);
        // 12-30 提前几天触达 1 月 2 日生日：算 2027 年的生日
        assertEquals("bday:2027", MktCampaignService.dedupKey(campaign(MktCampaignDO.TYPE_BIRTHDAY), "2026-12-30",
                member(1, 2, null), dec30));
        assertEquals("bday:2026", MktCampaignService.dedupKey(campaign(MktCampaignDO.TYPE_BIRTHDAY), "2026-12-30",
                member(12, 31, null), dec30));
        assertEquals("dormant:2026-11-01", MktCampaignService.dedupKey(campaign(MktCampaignDO.TYPE_DORMANT), "2026-12-30",
                member(1, 1, LocalDate.of(2026, 11, 1)), dec30));
        assertEquals("ONCE", MktCampaignService.dedupKey(campaign(MktCampaignDO.TYPE_COUPON_PUSH), "ONCE",
                member(1, 1, null), dec30));
    }

    @Test
    void renderTemplate() {
        assertEquals("张三，送你满减券，2026-12-17 前有效", MktTouchService.render("{nickname}，送你{couponName}，{expireDate} 前有效",
                "张三", "满减券", "1000", "2026-12-17"));
        assertEquals("会员你好", MktTouchService.render("{nickname}你好", null, null, null, null));
        assertTrue(MktTouchService.render("x".repeat(2000), null, null, null, null).length() <= 1000); // 不超过列宽
    }

    @Test
    void couponDiscount() {
        MktCouponService svc = new MktCouponService();
        MktCouponTemplateMapper mapper = mock(MktCouponTemplateMapper.class);
        ReflectionTestUtils.setField(svc, "mktCouponTemplateMapper", mapper);
        MktCouponTemplateDO cash = new MktCouponTemplateDO();
        cash.setId(1L);
        cash.setCouponType(MktCouponTemplateDO.CASH);
        cash.setFaceValue(1000L);
        cash.setMinSpend(5000L);
        cash.setMaxDiscount(0L);
        cash.setCurrency("CNY");
        cash.setStoreIds("[11]");
        MktCouponTemplateDO disc = new MktCouponTemplateDO();
        disc.setId(2L);
        disc.setCouponType(MktCouponTemplateDO.DISCOUNT);
        disc.setFaceValue(8800L);
        disc.setMinSpend(0L);
        disc.setMaxDiscount(500L);
        disc.setCurrency("CNY");
        when(mapper.selectById(1L)).thenReturn(cash);
        when(mapper.selectById(2L)).thenReturn(disc);
        LocalDateTime now = LocalDateTime.of(2026, 12, 10, 6, 0);
        MktCouponDO c = new MktCouponDO();
        c.setTemplateId(1L);
        c.setStatus(MktCouponDO.UNUSED);
        c.setExpiresAtUtc(now.plusDays(1));
        assertEquals(1000L, svc.discountFor(c, 11L, "CNY", 6000, now));
        assertEquals(COUPON_MIN_SPEND.getCode(), assertThrows(ServiceException.class,
                () -> svc.discountFor(c, 11L, "CNY", 4999, now)).getCode());
        assertEquals(COUPON_STORE_DENIED.getCode(), assertThrows(ServiceException.class,
                () -> svc.discountFor(c, 12L, "CNY", 6000, now)).getCode());
        assertEquals(COUPON_CURRENCY_MISMATCH.getCode(), assertThrows(ServiceException.class,
                () -> svc.discountFor(c, 11L, "THB", 6000, now)).getCode());
        assertEquals(COUPON_NOT_USABLE.getCode(), assertThrows(ServiceException.class,
                () -> svc.discountFor(c, 11L, "CNY", 6000, now.plusDays(1))).getCode());
        c.setTemplateId(2L);
        assertEquals(360L, svc.discountFor(c, 99L, "CNY", 3000, now)); // 3000 × 12%
        assertEquals(500L, svc.discountFor(c, 99L, "CNY", 6000, now)); // 720 封顶 500
        c.setTemplateId(1L);
        cash.setMinSpend(0L);
        assertEquals(800L, svc.discountFor(c, 11L, "CNY", 800, now)); // 立减不超过应收
        c.setStatus(MktCouponDO.USED);
        assertThrows(ServiceException.class, () -> svc.discountFor(c, 11L, "CNY", 6000, now));
    }

}
