package cn.iocoder.yudao.module.store.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.module.store.dal.dataobject.GlobalAccountDO;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface GlobalAccountMapper extends BaseMapperX<GlobalAccountDO> {

    default GlobalAccountDO selectByBlindIndex(String blindIndex) {
        return selectOne(GlobalAccountDO::getMobileBlindIndex, blindIndex);
    }

}
