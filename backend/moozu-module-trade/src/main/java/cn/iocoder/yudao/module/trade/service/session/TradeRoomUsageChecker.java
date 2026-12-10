package cn.iocoder.yudao.module.trade.service.session;

import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.store.api.room.RoomUsageChecker;
import cn.iocoder.yudao.module.trade.dal.dataobject.RoomOccupancyDO;
import cn.iocoder.yudao.module.trade.dal.mysql.RoomOccupancyMapper;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Component;

/**
 * 门店模块删除包房前的占用检查（实现 {@link RoomUsageChecker}）：包房上有未结束的占用段即不能删。
 * 占用段在开台时写入、结账完成 / 取消时才结束，所以进行中（OPEN）、结账中（SETTLING）以及被并入（MERGED）的会话都会挡住删除。
 * 门店模块已持有包房行锁，开台 / 转台写占用段前对包房行加共享锁，二者串行。
 */
@Component
public class TradeRoomUsageChecker implements RoomUsageChecker {

    @Resource
    private RoomOccupancyMapper tradeRoomUsageOccupancyMapper;

    @Override
    public String roomInUseReason(Long roomId) {
        if (tradeRoomUsageOccupancyMapper.selectCount(new LambdaQueryWrapperX<RoomOccupancyDO>()
                .eq(RoomOccupancyDO::getActiveRoomId, roomId)) > 0) {
            return "有进行中或结账中的开台会话";
        }
        return null;
    }

}
