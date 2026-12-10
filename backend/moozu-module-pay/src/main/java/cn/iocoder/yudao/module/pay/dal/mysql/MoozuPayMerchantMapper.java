package cn.iocoder.yudao.module.pay.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.pay.dal.dataobject.*;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/** 子商户配置（品牌级）。租户条件由拦截器追加 */
@Mapper
public interface MoozuPayMerchantMapper extends BaseMapperX<MoozuPayMerchantDO> {

    default MoozuPayMerchantDO selectByScope(String channel, Long scopeStoreId) {
        return selectOne(new LambdaQueryWrapperX<MoozuPayMerchantDO>()
                .eq(MoozuPayMerchantDO::getChannel, channel).eq(MoozuPayMerchantDO::getScopeStoreId, scopeStoreId));
    }

    default List<MoozuPayMerchantDO> selectListOrdered() {
        return selectList(new LambdaQueryWrapperX<MoozuPayMerchantDO>()
                .orderByAsc(MoozuPayMerchantDO::getChannel).orderByAsc(MoozuPayMerchantDO::getScopeStoreId));
    }

}
