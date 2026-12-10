package cn.iocoder.yudao.module.platform.service.entitlement;

import cn.iocoder.yudao.framework.store.core.util.StoreUtils;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.module.platform.dal.dataobject.SubscriptionDO;
import cn.iocoder.yudao.module.platform.dal.dataobject.UsageDailyDO;
import cn.iocoder.yudao.module.platform.dal.mysql.UsageDailyMapper;
import cn.iocoder.yudao.module.platform.framework.PlatformClock;
import cn.iocoder.yudao.module.platform.service.billing.SubscriptionStates;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import cn.iocoder.yudao.module.store.dal.mysql.RoomMapper;
import cn.iocoder.yudao.module.store.dal.mysql.StoreMapper;
import jakarta.annotation.Resource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;

/**
 * 品牌用量：门店数、包房数、门店营业日时钟；每日用量快照（包房超额按天计费的依据）。
 * 统计都在品牌（租户）上下文中执行，受租户隔离与行级安全约束。
 */
@Service
public class BrandUsageService {

    @Resource
    private StoreMapper storeMapper;
    @Resource
    private RoomMapper roomMapper;
    @Resource
    private UsageDailyMapper usageDailyMapper;
    @Resource
    private PlatformClock platformClock;

    /** 当前品牌门店数（品牌级表，租户拦截器带条件） */
    public long countStores() {
        return storeMapper.selectCount();
    }

    /** 当前品牌包房总数：包房是门店级表，这里是品牌内跨门店统计（仍受租户隔离），只取数量 */
    public long countRooms() {
        return StoreUtils.executeIgnore(() -> roomMapper.selectCount());
    }

    /** 当前品牌各门店的时区与营业日切换时间（只读判断用） */
    public List<SubscriptionStates.StoreClock> storeClocks() {
        return storeMapper.selectList().stream().map(BrandUsageService::toClock).toList();
    }

    public SubscriptionStates.StoreClock storeClock(Long storeId) {
        StoreDO store = storeMapper.selectById(storeId);
        return store == null ? null : toClock(store);
    }

    private static SubscriptionStates.StoreClock toClock(StoreDO s) {
        return new SubscriptionStates.StoreClock(s.getId(), ZoneId.of(s.getTimezone()), s.getBusinessDayCutover());
    }

    /** 在品牌上下文里统计并写当天快照（当天多次快照取最大包房数） */
    public UsageDailyDO snapshot(SubscriptionDO sub) {
        long[] counts = TenantUtils.execute(sub.getBrandTenantId(), () -> new long[]{countStores(), countRooms()});
        return upsertDaily(sub, (int) counts[0], (int) counts[1]);
    }

    /** 已在品牌上下文中、已知数量时直接写快照 */
    public UsageDailyDO upsertDaily(SubscriptionDO sub, int stores, int rooms) {
        LocalDate today = LocalDate.ofInstant(platformClock.now(), ZoneOffset.UTC);
        for (int attempt = 0; ; attempt++) {
            UsageDailyDO existing = usageDailyMapper.selectByBrandAndDate(sub.getBrandTenantId(), today);
            if (existing == null) {
                UsageDailyDO row = new UsageDailyDO();
                row.setBrandTenantId(sub.getBrandTenantId());
                row.setUsageDate(today);
                row.setStoreCount(stores);
                row.setRoomCount(rooms);
                row.setRoomQuota(sub.getRoomQuota());
                try {
                    usageDailyMapper.insert(row);
                    return row;
                } catch (DuplicateKeyException e) {
                    if (attempt > 2) {
                        throw e;
                    }
                    continue; // 并发插入同一天：改为更新
                }
            }
            UsageDailyDO update = new UsageDailyDO();
            update.setId(existing.getId());
            update.setStoreCount(stores);
            update.setRoomCount(Math.max(rooms, existing.getRoomCount()));
            update.setRoomQuota(sub.getRoomQuota() != null ? sub.getRoomQuota() : existing.getRoomQuota());
            usageDailyMapper.updateById(update);
            existing.setStoreCount(update.getStoreCount());
            existing.setRoomCount(update.getRoomCount());
            existing.setRoomQuota(update.getRoomQuota());
            return existing;
        }
    }

}
