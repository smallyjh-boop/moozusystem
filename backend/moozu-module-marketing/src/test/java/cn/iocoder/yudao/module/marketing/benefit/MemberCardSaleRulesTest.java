package cn.iocoder.yudao.module.marketing.benefit;

import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.time.LocalTime;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 次卡有效期：从售卡营业日起 validDays 天（含当天），到期时刻为营业日切换点（门店时区） */
class MemberCardSaleRulesTest {

    @Test
    void expiresAtBusinessDayCutover() {
        StoreDO store = new StoreDO();
        store.setTimezone("Asia/Shanghai");
        store.setBusinessDayCutover(LocalTime.of(6, 0));
        // 北京时间 2026-12-10 03:00（凌晨，仍属 12-09 营业日）售出 30 天卡 → 2027-01-08 06:00 北京 = 2027-01-07 22:00 UTC
        LocalDateTime soldUtc = LocalDateTime.of(2026, 12, 9, 19, 0);
        assertEquals(LocalDateTime.of(2027, 1, 7, 22, 0), MemberCardSaleService.expiresAt(store, soldUtc, 30));
        // 北京时间 2026-12-10 12:00 售出 1 天卡 → 2026-12-11 06:00 北京
        assertEquals(LocalDateTime.of(2026, 12, 10, 22, 0),
                MemberCardSaleService.expiresAt(store, LocalDateTime.of(2026, 12, 10, 4, 0), 1));
    }

}
