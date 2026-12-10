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

/** 门店菜单设置（门店级） */
@Mapper
public interface SvcStoreSkuMapper extends BaseMapperX<SvcStoreSkuDO> {

    default SvcStoreSkuDO selectBySkuId(Long skuId) {
        return selectOne(SvcStoreSkuDO::getSkuId, skuId);
    }

}
