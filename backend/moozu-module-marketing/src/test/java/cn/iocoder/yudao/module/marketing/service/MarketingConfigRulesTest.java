package cn.iocoder.yudao.module.marketing.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** 规则确认单第 47 条：退订只拦消息不拦券（默认）/ 退订也不发券（配置后） */
class MarketingConfigRulesTest {

    @Test
    void unsubscribeBlocksCouponOnlyWhenConfigured() {
        assertFalse(MktTouchService.skipCouponForUnsubscribed(true, false), "默认：退订的会员券照发");
        assertTrue(MktTouchService.skipCouponForUnsubscribed(true, true), "配置后：退订的会员不发券");
        assertFalse(MktTouchService.skipCouponForUnsubscribed(false, true), "没退订的照常发券");
    }

}
