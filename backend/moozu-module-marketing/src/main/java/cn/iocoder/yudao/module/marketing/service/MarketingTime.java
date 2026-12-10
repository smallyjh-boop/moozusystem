package cn.iocoder.yudao.module.marketing.service;

import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import cn.iocoder.yudao.module.store.dal.mysql.StoreMapper;
import cn.iocoder.yudao.module.store.service.store.BusinessDayUtils;
import cn.iocoder.yudao.module.trade.service.TradeClock;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Comparator;

/**
 * 营销 / 会员权益用的时间：与交易同一时钟（TradeClock，本地调试可拨快）；品牌级的"今天"按品牌第一家门店的时区与营业日切换点。
 */
@Component
public class MarketingTime {

    @Resource
    private TradeClock clock;
    @Resource
    private StoreMapper storeMapper;

    public LocalDateTime nowUtc() {
        return BusinessDayUtils.utc(clock.now());
    }

    /** 品牌今天（营业日）：第一家门店的时区 + 营业日切换点；还没有门店时按 Asia/Shanghai 自然日 */
    public LocalDate brandToday() {
        StoreDO store = storeMapper.selectList().stream().min(Comparator.comparing(StoreDO::getId)).orElse(null);
        if (store == null) {
            return LocalDate.ofInstant(clock.now(), ZoneId.of("Asia/Shanghai"));
        }
        return BusinessDayUtils.businessDate(store, clock.now());
    }

    public ZoneId brandZone() {
        return storeMapper.selectList().stream().min(Comparator.comparing(StoreDO::getId))
                .map(s -> ZoneId.of(s.getTimezone())).orElse(ZoneId.of("Asia/Shanghai"));
    }

}
