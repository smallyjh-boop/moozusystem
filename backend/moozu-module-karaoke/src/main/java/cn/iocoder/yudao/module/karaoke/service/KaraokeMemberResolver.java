package cn.iocoder.yudao.module.karaoke.service;

import cn.iocoder.yudao.module.trade.dal.dataobject.RoomSessionDO;
import org.springframework.stereotype.Component;

/**
 * 点歌记录的会员：优先用请求里带的 memberId（员工代点、以后的扫码顾客令牌），否则从开台会话读取。
 *
 * TODO（会员模块 V2.7.x 合入后）：moozu_room_session 会新增 member_id 列，RoomSessionDO 加 memberId 字段后，
 * 这里改成 {@code return session.getMemberId();}。本期会话上还没有会员，返回空。
 */
@Component
public class KaraokeMemberResolver {

    public Long resolve(RoomSessionDO session, Long requestMemberId) {
        if (requestMemberId != null) {
            return requestMemberId;
        }
        return null;
    }

}
