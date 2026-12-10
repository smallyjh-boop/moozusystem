package cn.iocoder.yudao.module.edge.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.module.edge.dal.dataobject.StoreLeaseDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/**
 * 门店租约。所有状态转换都是带条件的原子 UPDATE（比较 epoch / 到期时间），到期判断用数据库时间。
 * tenant_id、store_id 条件由租户、门店拦截器自动追加。
 */
@Mapper
public interface StoreLeaseMapper extends BaseMapperX<StoreLeaseDO> {

    String NOW = "(statement_timestamp() AT TIME ZONE 'utc')"; // PostgreSQL：数据库 UTC 时间（同一语句内取值一致）

    @Select("SELECT id, tenant_id, store_id, holder, gateway_id, epoch, expires_at_utc, acquired_at_utc, "
            + "last_heartbeat_utc, reclaimed_at_utc, " + NOW + " AS db_now_utc, "
            + "CASE WHEN holder = 'GATEWAY' AND expires_at_utc >= " + NOW + " THEN 1 ELSE 0 END AS gateway_active_flag, "
            + "CAST(EXTRACT(EPOCH FROM (expires_at_utc - " + NOW + ")) * 1000 AS bigint) AS remaining_ms "
            + "FROM moozu_edge_store_lease WHERE deleted = 0")
    StoreLeaseDO selectCurrent();

    /** 获取：云端持有、已过期、或本网关自己（重启后重新获取）时成功；epoch + 1 使旧令牌全部失效 */
    @Update("UPDATE moozu_edge_store_lease SET holder = 'GATEWAY', gateway_id = #{gatewayId}, epoch = epoch + 1, "
            + "expires_at_utc = " + NOW + " + make_interval(secs => #{ttlMicros} / 1000000.0), acquired_at_utc = " + NOW + ", "
            + "last_heartbeat_utc = " + NOW + " "
            + "WHERE id = #{id} AND epoch = #{epoch} "
            + "AND (holder = 'CLOUD' OR expires_at_utc < " + NOW + " OR gateway_id = #{gatewayId})")
    int acquire(@Param("id") Long id, @Param("epoch") long epoch, @Param("gatewayId") String gatewayId,
                @Param("ttlMicros") long ttlMicros);

    /** 续约：必须是同一网关、同一 epoch、且尚未过期（过期即视为已回到云端，只能重新获取） */
    @Update("UPDATE moozu_edge_store_lease SET expires_at_utc = " + NOW + " + make_interval(secs => #{ttlMicros} / 1000000.0), "
            + "last_heartbeat_utc = " + NOW + " "
            + "WHERE id = #{id} AND holder = 'GATEWAY' AND gateway_id = #{gatewayId} AND epoch = #{epoch} "
            + "AND expires_at_utc >= " + NOW)
    int renew(@Param("id") Long id, @Param("gatewayId") String gatewayId, @Param("epoch") long epoch,
              @Param("ttlMicros") long ttlMicros);

    /** 释放（交还云端）：epoch + 1 */
    @Update("UPDATE moozu_edge_store_lease SET holder = 'CLOUD', epoch = epoch + 1, expires_at_utc = NULL "
            + "WHERE id = #{id} AND holder = 'GATEWAY' AND gateway_id = #{gatewayId} AND epoch = #{epoch}")
    int release(@Param("id") Long id, @Param("gatewayId") String gatewayId, @Param("epoch") long epoch);

    /** 收回：网关心跳超时，租约回到云端；epoch + 1（旧网关的令牌从此失效） */
    @Update("UPDATE moozu_edge_store_lease SET holder = 'CLOUD', epoch = epoch + 1, expires_at_utc = NULL, "
            + "reclaimed_at_utc = " + NOW + " "
            + "WHERE id = #{id} AND holder = 'GATEWAY' AND expires_at_utc < " + NOW)
    int reclaimIfExpired(@Param("id") Long id);

}
