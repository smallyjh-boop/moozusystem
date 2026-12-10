package cn.iocoder.yudao.module.store.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.module.store.dal.dataobject.BrandConfigDO;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 品牌级配置（租户拦截器自动加 tenant_id） */
@Mapper
public interface BrandConfigMapper extends BaseMapperX<BrandConfigDO> {

    default BrandConfigDO selectByKey(String key) {
        return selectOne(BrandConfigDO::getConfigKey, key);
    }

    /** 物理删除：唯一键 (tenant_id, config_key) 不含 deleted，逻辑删除后无法再设置同一键 */
    @Delete("DELETE FROM moozu_config_brand WHERE config_key = #{key}")
    int deleteByKey(@Param("key") String key);

}
