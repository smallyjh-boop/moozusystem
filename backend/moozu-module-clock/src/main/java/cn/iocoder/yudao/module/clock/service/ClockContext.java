package cn.iocoder.yudao.module.clock.service;

import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import cn.iocoder.yudao.module.store.dal.mysql.StoreMapper;
import cn.iocoder.yudao.module.store.service.store.BusinessDayUtils;
import cn.iocoder.yudao.module.trade.service.TradeClock;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

/** 钟房用的当前时间、当前门店、营业日（时间与交易模块共用 TradeClock，调试时钟前拨同样生效） */
@Component
public class ClockContext {

    @Resource
    private TradeClock clock;
    @Resource
    private StoreMapper storeMapper;

    public Instant now() {
        return clock.now();
    }

    /** 截到毫秒，与 timestamp(3) 列一致（避免数据库四舍五入后区间端点与内存值不同） */
    public LocalDateTime nowUtc() {
        return BusinessDayUtils.utc(clock.now()).truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
    }

    public StoreDO store() {
        return storeMapper.selectById(StoreContextHolder.getRequiredStoreId());
    }

    public LocalDate businessDate() {
        return BusinessDayUtils.businessDate(store(), clock.now());
    }

    public static Instant toInstant(LocalDateTime utc) {
        return utc.toInstant(ZoneOffset.UTC);
    }

}
