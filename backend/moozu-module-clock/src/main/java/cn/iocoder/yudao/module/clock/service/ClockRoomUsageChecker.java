package cn.iocoder.yudao.module.clock.service;

import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.clock.dal.dataobject.ClockOrderDO;
import cn.iocoder.yudao.module.clock.dal.mysql.ClockOrderMapper;
import cn.iocoder.yudao.module.store.api.room.RoomUsageChecker;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Component;

/**
 * 门店模块删除包房前的占用检查（实现 {@link RoomUsageChecker}）：包房里有进行中（已派 / 上钟中）的钟不能删。
 * 删除包房随后还会逐个锁客位行并走 {@link ClockSeatUsageChecker}，与派钟锁客位行串行。
 */
@Component
public class ClockRoomUsageChecker implements RoomUsageChecker {

    @Resource
    private ClockOrderMapper clockRoomUsageOrderMapper;

    @Override
    public String roomInUseReason(Long roomId) {
        long active = clockRoomUsageOrderMapper.selectCount(new LambdaQueryWrapperX<ClockOrderDO>()
                .eq(ClockOrderDO::getRoomId, roomId).in(ClockOrderDO::getStatus, ClockOrderDO.ACTIVE));
        return active > 0 ? "有 " + active + " 个进行中的钟" : null;
    }

}
