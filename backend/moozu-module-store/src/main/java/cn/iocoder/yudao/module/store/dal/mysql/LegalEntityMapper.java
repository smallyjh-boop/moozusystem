package cn.iocoder.yudao.module.store.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.module.store.dal.dataobject.LegalEntityDO;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/** 经营主体（品牌级，租户条件由拦截器追加） */
@Mapper
public interface LegalEntityMapper extends BaseMapperX<LegalEntityDO> {

    /** 锁主体行：删除主体与用它开新店互斥 */
    @Select("SELECT * FROM moozu_legal_entity WHERE id = #{id} AND deleted = 0 FOR UPDATE")
    LegalEntityDO selectByIdForUpdate(@Param("id") Long id);

}
