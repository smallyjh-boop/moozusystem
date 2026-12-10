package cn.iocoder.yudao.module.roomsvc.service;

import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.*;

/** 规则确认单第 37、39 条：商品默认上架、取消预订退定金（默认值 + 改配置后的行为） */
class SvcConfigRulesTest {

    static final LocalDateTime START = LocalDateTime.of(2026, 12, 10, 12, 0);

    @Test
    void productDefaultOnShelf() {
        assertTrue(SvcMenuService.onShelf(null, true), "默认：门店没设置的商品上架");
        assertFalse(SvcMenuService.onShelf(null, false), "改为默认不上架");
        assertTrue(SvcMenuService.onShelf(true, false), "门店单独上架的不受默认值影响");
        assertFalse(SvcMenuService.onShelf(false, true), "门店单独下架的不受默认值影响");
    }

    @Test
    void cancelRefundsDepositByConfig() {
        // 默认 0：取消一律退定金（开始前 1 分钟、甚至已过开始时间也退）
        assertTrue(ReservationService.refundOnCancel(START, START.minusMinutes(1), 0));
        assertTrue(ReservationService.refundOnCancel(START, START.plusMinutes(5), 0));
        // 改为提前 120 分钟取消才退
        assertTrue(ReservationService.refundOnCancel(START, START.minusMinutes(120), 120));
        assertFalse(ReservationService.refundOnCancel(START, START.minusMinutes(119), 120));
    }

}
