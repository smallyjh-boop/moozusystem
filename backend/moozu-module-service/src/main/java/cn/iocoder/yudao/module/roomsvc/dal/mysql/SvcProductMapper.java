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

/** 菜单商品（品牌级） */
@Mapper
public interface SvcProductMapper extends BaseMapperX<SvcProductDO> {

    default SvcProductDO selectByCode(String code) {
        return selectOne(SvcProductDO::getCode, code);
    }

    default List<SvcProductDO> selectListOrdered() {
        return selectList(new LambdaQueryWrapperX<SvcProductDO>().orderByAsc(SvcProductDO::getSort).orderByAsc(SvcProductDO::getId));
    }

}
