package cn.iocoder.yudao.module.clock.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.module.clock.dal.dataobject.TechnicianSkillDO;
import org.apache.ibatis.annotations.Mapper;

import java.util.Collection;
import java.util.List;

/** 技师技能（品牌级） */
@Mapper
public interface TechnicianSkillMapper extends BaseMapperX<TechnicianSkillDO> {

    default List<TechnicianSkillDO> selectListByTechnicianIds(Collection<Long> technicianIds) {
        return selectList(TechnicianSkillDO::getTechnicianId, technicianIds);
    }

    default List<TechnicianSkillDO> selectListByTechnicianId(Long technicianId) {
        return selectList(TechnicianSkillDO::getTechnicianId, technicianId);
    }

    default boolean exists(Long technicianId, Long itemId) {
        return selectOne(TechnicianSkillDO::getTechnicianId, technicianId, TechnicianSkillDO::getItemId, itemId) != null;
    }

    default int deleteByTechnicianId(Long technicianId) {
        return delete(TechnicianSkillDO::getTechnicianId, technicianId);
    }

}
