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

/** 还款核销明细（品牌级） */
@Mapper
public interface CorpRepaymentAllocMapper extends BaseMapperX<CorpRepaymentAllocDO> {

    default List<CorpRepaymentAllocDO> selectListByRepaymentId(Long repaymentId) {
        return selectList(CorpRepaymentAllocDO::getRepaymentId, repaymentId);
    }

}
