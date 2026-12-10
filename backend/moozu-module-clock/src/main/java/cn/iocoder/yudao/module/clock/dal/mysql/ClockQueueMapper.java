package cn.iocoder.yudao.module.clock.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.module.clock.dal.dataobject.ClockQueueDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Update;

/** 轮钟队列锁行（门店级：租户、门店拦截器自动加 tenant_id / store_id 条件，每店一行） */
@Mapper
public interface ClockQueueMapper extends BaseMapperX<ClockQueueDO> {

    /** 取得本门店派钟锁（行锁持有到事务结束）；返回 0 表示本门店还没有锁行 */
    @Update("UPDATE moozu_clock_queue SET dispatch_seq = dispatch_seq + 1 WHERE deleted = 0")
    int lock();

    default ClockQueueDO selectForStore() {
        return selectFirstOne(new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<>());
    }

}
