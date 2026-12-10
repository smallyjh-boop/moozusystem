package cn.iocoder.yudao.module.clock.service;

import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.clock.dal.mysql.ClockOrderMapper;
import cn.iocoder.yudao.module.store.api.room.RoomSeatUsageChecker;
import cn.iocoder.yudao.module.trade.dal.dataobject.RoomOccupancyDO;
import cn.iocoder.yudao.module.trade.dal.mysql.RoomOccupancyMapper;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Component;

/**
 * 门店模块删除客位前的占用检查（实现 {@link RoomSeatUsageChecker}）：
 * 客位上有进行中（已派 / 上钟中）的钟，或客位所在包房正在开台（有未结束的占用段）时不能删。
 * 门店模块已持有客位行锁，派钟也锁同一行，所以"查到没有钟 → 删除"之间不会插进新钟。
 */
@Component
public class ClockSeatUsageChecker implements RoomSeatUsageChecker {

    @Resource
    private ClockOrderMapper clockSeatOrderMapper;
    @Resource
    private RoomOccupancyMapper clockSeatOccupancyMapper;

    @Override
    public String seatInUseReason(Long roomId, Long seatId) {
        if (clockSeatOrderMapper.selectActiveCountBySeat(seatId) > 0) {
            return "有进行中的钟";
        }
        if (clockSeatOccupancyMapper.selectCount(new LambdaQueryWrapperX<RoomOccupancyDO>()
                .eq(RoomOccupancyDO::getActiveRoomId, roomId)) > 0) {
            return "所在包房正在开台";
        }
        return null;
    }

}
