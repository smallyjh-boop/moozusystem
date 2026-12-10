package cn.iocoder.yudao.module.clock.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.clock.dal.dataobject.ClockExtensionDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

/** 加钟请求（门店级） */
@Mapper
public interface ClockExtensionMapper extends BaseMapperX<ClockExtensionDO> {

    default ClockExtensionDO selectByIdempotencyKey(String key) {
        return selectOne(ClockExtensionDO::getIdempotencyKey, key);
    }

    /** 按令牌摘要查（顾客扫码时不知道门店）：调用方必须在 StoreUtils.executeIgnore 下调用，仍受租户隔离 */
    default ClockExtensionDO selectByTokenHashAcrossStores(String tokenHash) {
        return selectOne(ClockExtensionDO::getTokenHash, tokenHash);
    }

    default List<ClockExtensionDO> selectListByOrderId(Long orderId) {
        return selectList(new LambdaQueryWrapperX<ClockExtensionDO>().eq(ClockExtensionDO::getOrderId, orderId)
                .orderByAsc(ClockExtensionDO::getRequestedAtUtc));
    }

    default List<ClockExtensionDO> selectPendingListByOrderId(Long orderId) {
        return selectList(ClockExtensionDO::getOrderId, orderId, ClockExtensionDO::getStatus, ClockExtensionDO.PENDING);
    }

    /** 待确认 → 已确认 / 作废 / 撤回（条件原子更新，只能处理一次） */
    @Update("UPDATE moozu_clock_extension SET status = #{to}, resolved_at_utc = #{now}, confirm_channel = #{channel} "
            + "WHERE id = #{id} AND status = 'PENDING'")
    int resolve(@Param("id") Long id, @Param("to") String to, @Param("now") LocalDateTime now,
                @Param("channel") String channel);

}
