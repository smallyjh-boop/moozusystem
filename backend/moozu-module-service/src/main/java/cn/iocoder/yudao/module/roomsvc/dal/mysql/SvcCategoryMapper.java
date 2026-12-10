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

/** 菜单分类（品牌级） */
@Mapper
public interface SvcCategoryMapper extends BaseMapperX<SvcCategoryDO> {

    default List<SvcCategoryDO> selectListOrdered() {
        return selectList(new LambdaQueryWrapperX<SvcCategoryDO>().orderByAsc(SvcCategoryDO::getSort).orderByAsc(SvcCategoryDO::getId));
    }

    default SvcCategoryDO selectByName(String name) {
        return selectOne(SvcCategoryDO::getName, name);
    }

}
