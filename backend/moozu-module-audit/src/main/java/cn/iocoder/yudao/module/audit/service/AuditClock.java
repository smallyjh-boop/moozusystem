package cn.iocoder.yudao.module.audit.service;

import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import cn.iocoder.yudao.module.store.dal.mysql.StoreMapper;
import cn.iocoder.yudao.module.store.service.store.BusinessDayUtils;
import cn.iocoder.yudao.module.trade.service.TradeClock;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Component;

import java.time.*;

/**
 * 防飞单与报表用的时间：与交易同一个时钟（本地调试时钟可拨，离线重放时固定为业务时间），营业日按门店时区 + 切换时间。
 */
@Component
public class AuditClock {

    @Resource
    private TradeClock auditTradeClock;
    @Resource
    private StoreMapper auditStoreMapper;

    public Instant now() {
        return auditTradeClock.now();
    }

    public LocalDateTime nowUtc() {
        return BusinessDayUtils.utc(now());
    }

    /** 当前门店（门店上下文） */
    public StoreDO store() {
        return auditStoreMapper.selectById(StoreContextHolder.getRequiredStoreId());
    }

    public LocalDate businessDate(StoreDO store) {
        return BusinessDayUtils.businessDate(store, now());
    }

    /** 当前门店的当前营业日 */
    public LocalDate businessDate() {
        return businessDate(store());
    }

    /** 营业日窗口 [开始, 结束)（UTC） */
    public record DayWindow(LocalDateTime startUtc, LocalDateTime endUtc) {
        public long minutes() {
            return Duration.between(startUtc, endUtc).toMinutes();
        }
    }

    public static DayWindow window(StoreDO store, LocalDate businessDate) {
        ZoneId zone = ZoneId.of(store.getTimezone());
        LocalTime cut = store.getBusinessDayCutover() == null ? LocalTime.MIDNIGHT : store.getBusinessDayCutover();
        Instant start = businessDate.atTime(cut).atZone(zone).toInstant();
        Instant end = businessDate.plusDays(1).atTime(cut).atZone(zone).toInstant();
        return new DayWindow(BusinessDayUtils.utc(start), BusinessDayUtils.utc(end));
    }

}
