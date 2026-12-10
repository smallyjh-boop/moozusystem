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

/** 挂账签单人（品牌级） */
@Mapper
public interface CorpSignerMapper extends BaseMapperX<CorpSignerDO> {

    default List<CorpSignerDO> selectListByCustomerId(Long customerId) {
        return selectList(new LambdaQueryWrapperX<CorpSignerDO>().eq(CorpSignerDO::getCustomerId, customerId)
                .orderByAsc(CorpSignerDO::getId));
    }

}
