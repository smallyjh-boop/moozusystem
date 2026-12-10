package cn.iocoder.yudao.module.store.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreConfigDO;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 门店级配置覆盖（租户 + 门店拦截器自动加条件，必须在门店上下文中调用） */
@Mapper
public interface StoreConfigMapper extends BaseMapperX<StoreConfigDO> {

    default StoreConfigDO selectByKey(String key) {
        return selectOne(StoreConfigDO::getConfigKey, key);
    }

    /** 物理删除：唯一键 (tenant_id, store_id, config_key) 不含 deleted */
    @Delete("DELETE FROM moozu_config_store WHERE config_key = #{key}")
    int deleteByKey(@Param("key") String key);

}
