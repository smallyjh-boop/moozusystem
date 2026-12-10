package cn.iocoder.yudao.module.roomsvc.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.roomsvc.dal.dataobject.*;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;

/** 预订锁行（门店级，每店一行） */
@Mapper
public interface ReservationLockMapper extends BaseMapperX<ReservationLockDO> {

    /** 取得本门店预订锁（行锁持有到事务结束）；返回 0 表示还没有锁行 */
    @Update("UPDATE moozu_svc_reservation_lock SET lock_seq = lock_seq + 1 WHERE deleted = 0")
    int lock();

    default ReservationLockDO selectForStore() {
        return selectFirstOne(new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<>());
    }

}
