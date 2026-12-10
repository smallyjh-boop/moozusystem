package cn.iocoder.yudao.module.device.service;

import org.junit.jupiter.api.Test;

import java.time.LocalTime;

import static org.junit.jupiter.api.Assertions.*;

/** 规则确认单第 21、22 条：禁止升级时段、手动通电保持期（默认值 + 改配置后的行为） */
class DeviceStoreClockConfigTest {

    @Test
    void upgradeBlackoutDefaultAndConfigured() {
        // 默认 18 点到次日 4 点
        assertTrue(DeviceStoreClock.inBlackout(LocalTime.of(20, 0), 18, 4));
        assertTrue(DeviceStoreClock.inBlackout(LocalTime.of(3, 59), 18, 4));
        assertFalse(DeviceStoreClock.inBlackout(LocalTime.of(10, 0), 18, 4));
        // 门店改为 22 点到 6 点：20 点可以升级，5 点不行
        assertFalse(DeviceStoreClock.inBlackout(LocalTime.of(20, 0), 22, 6));
        assertTrue(DeviceStoreClock.inBlackout(LocalTime.of(5, 0), 22, 6));
        // 开始 = 结束：不设禁止时段（白天营业的门店也可整天关闭限制）
        assertFalse(DeviceStoreClock.inBlackout(LocalTime.of(20, 0), 0, 0));
    }

    @Test
    void manualHoldDefaultAndConfigured() {
        assertEquals(30, DeviceStoreClock.holdMinutes(null, 30), "不填用门店配置（默认 30）");
        assertEquals(60, DeviceStoreClock.holdMinutes(null, 60), "门店改成 60");
        assertEquals(10, DeviceStoreClock.holdMinutes(10, 60), "手动填写优先");
        assertEquals(24 * 60, DeviceStoreClock.holdMinutes(99999, 30));
    }

}
