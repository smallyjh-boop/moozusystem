package cn.iocoder.yudao.module.store.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import org.apache.ibatis.annotations.Mapper;

import java.util.Collection;
import java.util.List;

@Mapper
public interface StoreMapper extends BaseMapperX<StoreDO> {

    default StoreDO selectByCode(String code) {
        return selectOne(StoreDO::getCode, code);
    }

    default List<StoreDO> selectListByIds(Collection<Long> ids) {
        return selectList(new LambdaQueryWrapperX<StoreDO>().in(StoreDO::getId, ids).orderByAsc(StoreDO::getCode));
    }

}
