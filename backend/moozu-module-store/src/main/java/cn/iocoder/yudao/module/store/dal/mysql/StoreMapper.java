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

    /** 品牌门店列表：限定在可访问门店内，按名称 / 编码模糊、状态、经营主体筛 */
    default List<StoreDO> selectListByIds(Collection<Long> ids, String keyword, Integer status, Long legalEntityId) {
        LambdaQueryWrapperX<StoreDO> query = new LambdaQueryWrapperX<StoreDO>();
        query.in(StoreDO::getId, ids)
                .eqIfPresent(StoreDO::getStatus, status)
                .eqIfPresent(StoreDO::getLegalEntityId, legalEntityId);
        if (keyword != null && !keyword.isBlank()) {
            String k = keyword.trim();
            query.and(w -> w.like(StoreDO::getName, k).or().like(StoreDO::getCode, k));
        }
        return selectList(query.orderByAsc(StoreDO::getCode));
    }

    default long selectCountByLegalEntity(Long legalEntityId) {
        return selectCount(StoreDO::getLegalEntityId, legalEntityId);
    }

}
