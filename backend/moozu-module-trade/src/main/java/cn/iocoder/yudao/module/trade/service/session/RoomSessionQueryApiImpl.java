package cn.iocoder.yudao.module.trade.service.session;

import cn.iocoder.yudao.module.trade.api.RoomSessionQueryApi;
import cn.iocoder.yudao.module.trade.dal.dataobject.RoomSessionDO;
import cn.iocoder.yudao.module.trade.dal.mysql.RoomSessionMapper;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Component;

import java.util.List;

/** {@link RoomSessionQueryApi} 实现：只读 */
@Component
public class RoomSessionQueryApiImpl implements RoomSessionQueryApi {

    @Resource
    private RoomSessionMapper tradeQueryRoomSessionMapper;

    @Override
    public List<Long> listMergedSessionIds(Long targetSessionId) {
        if (targetSessionId == null) {
            return List.of();
        }
        return tradeQueryRoomSessionMapper.selectListByMergedInto(targetSessionId).stream()
                .map(RoomSessionDO::getId).toList();
    }

}
