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

/** 点单明细（门店级） */
@Mapper
public interface SvcOrderLineMapper extends BaseMapperX<SvcOrderLineDO> {

    default List<SvcOrderLineDO> selectListByOrderIds(Collection<Long> orderIds) {
        return selectList(new LambdaQueryWrapperX<SvcOrderLineDO>().in(SvcOrderLineDO::getOrderId, orderIds)
                .orderByAsc(SvcOrderLineDO::getOrderId).orderByAsc(SvcOrderLineDO::getLineNo));
    }

}
