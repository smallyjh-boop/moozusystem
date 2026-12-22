package cn.iocoder.yudao.module.app.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.app.dal.dataobject.StoreGuestWifiDO;
import org.apache.ibatis.annotations.Mapper;

/** 本店顾客 Wi-Fi（门店级，每店一行） */
@Mapper
public interface StoreGuestWifiMapper extends BaseMapperX<StoreGuestWifiDO> {

    default StoreGuestWifiDO selectCurrent() {
        return selectOne(new LambdaQueryWrapperX<StoreGuestWifiDO>().orderByAsc(StoreGuestWifiDO::getId).last("LIMIT 1"));
    }

}
