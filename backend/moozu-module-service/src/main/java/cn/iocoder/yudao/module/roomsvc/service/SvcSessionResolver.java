package cn.iocoder.yudao.module.roomsvc.service;

import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.trade.dal.dataobject.RoomOccupancyDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.RoomSessionDO;
import cn.iocoder.yudao.module.trade.dal.mysql.RoomOccupancyMapper;
import cn.iocoder.yudao.module.trade.dal.mysql.RoomSessionMapper;
import cn.iocoder.yudao.module.trade.service.session.RoomSessionService;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Component;

/**
 * 包房 → 当前开台会话；会话 → 写账会话（并房后沿 merged_into 找到目标会话）。门店上下文内调用，只读。
 */
@Component
public class SvcSessionResolver {

    @Resource
    private RoomOccupancyMapper roomOccupancyMapper;
    @Resource
    private RoomSessionMapper roomSessionMapper;

    /** 包房当前占用它的会话（未开台返回 null） */
    public RoomSessionDO occupyingSession(Long roomId) {
        RoomOccupancyDO occ = roomOccupancyMapper.selectOne(new LambdaQueryWrapperX<RoomOccupancyDO>()
                .eq(RoomOccupancyDO::getActiveRoomId, roomId));
        return occ == null ? null : roomSessionMapper.selectById(occ.getSessionId());
    }

    /** 会话当前占用的包房（已结束返回 null） */
    public Long currentRoomId(Long sessionId) {
        RoomOccupancyDO occ = roomOccupancyMapper.selectActiveBySession(sessionId);
        return occ == null ? null : occ.getRoomId();
    }

    /** 写账会话：并房后为并入目标会话 */
    public RoomSessionDO billingSession(Long sessionId) {
        RoomSessionDO s = roomSessionMapper.selectById(sessionId);
        for (int i = 0; i < 10 && s != null && s.getMergedIntoSessionId() != null; i++) {
            s = roomSessionMapper.selectById(s.getMergedIntoSessionId());
        }
        return s;
    }

    /** 写账会话是否仍在消费中 */
    public RoomSessionDO openBillingSession(Long sessionId) {
        RoomSessionDO s = billingSession(sessionId);
        return s != null && RoomSessionService.OPEN.equals(s.getStatus()) ? s : null;
    }

}
