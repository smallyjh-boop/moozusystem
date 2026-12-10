package cn.iocoder.yudao.module.karaoke.service;

import cn.iocoder.yudao.module.trade.dal.dataobject.RoomSessionDO;
import org.springframework.stereotype.Component;

/**
 * 点歌记录的会员：优先用请求里带的 memberId（员工代点、以后的扫码顾客令牌），否则从开台会话读取。
 */
@Component
public class KaraokeMemberResolver {

    public Long resolve(RoomSessionDO session, Long requestMemberId) {
        if (requestMemberId != null) {
            return requestMemberId;
        }
        return session == null ? null : session.getMemberId();
    }

}
