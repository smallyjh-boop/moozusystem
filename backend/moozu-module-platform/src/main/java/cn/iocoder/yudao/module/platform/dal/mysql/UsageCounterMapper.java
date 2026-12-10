package cn.iocoder.yudao.module.platform.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.module.platform.dal.dataobject.UsageCounterDO;
import org.apache.ibatis.annotations.Mapper;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface UsageCounterMapper extends BaseMapperX<UsageCounterDO> {

    default UsageCounterDO selectByKey(String quotaKey, LocalDateTime periodStart) {
        return selectOne(UsageCounterDO::getQuotaKey, quotaKey, UsageCounterDO::getPeriodStartUtc, periodStart);
    }

    /** 原子累加（品牌级：租户拦截器自动追加 tenant_id 条件） */
    @Update("UPDATE moozu_platform_usage_counter SET used = used + #{amount} "
            + "WHERE quota_key = #{quotaKey} AND period_start_utc = #{periodStart} AND deleted = 0")
    int increment(@Param("quotaKey") String quotaKey, @Param("periodStart") LocalDateTime periodStart,
                  @Param("amount") long amount);

    /** 已结束周期、尚未计费的计数 */
    default List<UsageCounterDO> selectUnbilledBefore(LocalDateTime periodStart) {
        return selectList(new LambdaQueryWrapperX<UsageCounterDO>().lt(UsageCounterDO::getPeriodStartUtc, periodStart)
                .isNull(UsageCounterDO::getBilledBillId));
    }

}
