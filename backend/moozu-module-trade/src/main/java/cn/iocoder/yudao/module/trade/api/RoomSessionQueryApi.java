package cn.iocoder.yudao.module.trade.api;

import java.util.List;

/**
 * 开台会话只读查询（给其他模块用，不暴露写操作）。调用方需在门店上下文中。
 */
public interface RoomSessionQueryApi {

    /**
     * 并入（并房）到某主会话的会话编号（merged_into_session_id = 主会话），没有返回空列表。
     */
    List<Long> listMergedSessionIds(Long targetSessionId);

}
