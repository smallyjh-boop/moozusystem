package cn.iocoder.yudao.module.pay.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.pay.dal.dataobject.*;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

@Mapper
public interface MoozuPayNotifyLogMapper extends BaseMapperX<MoozuPayNotifyLogDO> {

    default List<MoozuPayNotifyLogDO> selectListByOrderNo(String orderNo) {
        return selectList(new LambdaQueryWrapperX<MoozuPayNotifyLogDO>().eq(MoozuPayNotifyLogDO::getOrderNo, orderNo)
                .orderByAsc(MoozuPayNotifyLogDO::getReceivedAtUtc));
    }

}
