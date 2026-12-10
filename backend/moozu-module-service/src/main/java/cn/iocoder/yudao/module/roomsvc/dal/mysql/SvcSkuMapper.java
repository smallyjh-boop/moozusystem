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

/** 商品规格（品牌级） */
@Mapper
public interface SvcSkuMapper extends BaseMapperX<SvcSkuDO> {

    default List<SvcSkuDO> selectListByProductIds(Collection<Long> productIds) {
        return selectList(new LambdaQueryWrapperX<SvcSkuDO>().in(SvcSkuDO::getProductId, productIds)
                .orderByAsc(SvcSkuDO::getSort).orderByAsc(SvcSkuDO::getId));
    }

    default SvcSkuDO selectByProductAndSpec(Long productId, String specName) {
        return selectOne(SvcSkuDO::getProductId, productId, SvcSkuDO::getSpecName, specName);
    }

}
