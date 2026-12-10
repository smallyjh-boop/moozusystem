package cn.iocoder.yudao.module.clock.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.clock.dal.dataobject.TechnicianDO;
import org.apache.ibatis.annotations.Mapper;

import java.util.List;

/** 技师档案（品牌级） */
@Mapper
public interface TechnicianMapper extends BaseMapperX<TechnicianDO> {

    default TechnicianDO selectByTechNo(String techNo) {
        return selectOne(TechnicianDO::getTechNo, techNo);
    }

    default TechnicianDO selectByUserId(Long userId) {
        return selectOne(TechnicianDO::getUserId, userId);
    }

    default List<TechnicianDO> selectListOrdered() {
        return selectList(new LambdaQueryWrapperX<TechnicianDO>().orderByAsc(TechnicianDO::getTechNo));
    }

}
