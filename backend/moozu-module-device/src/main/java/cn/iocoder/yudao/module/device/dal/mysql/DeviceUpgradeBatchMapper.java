package cn.iocoder.yudao.module.device.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.device.dal.dataobject.DeviceUpgradeBatchDO;
import org.apache.ibatis.annotations.Mapper;

import java.util.List;

/** 设备升级批次（品牌级）。tenant_id 条件由租户拦截器自动追加 */
@Mapper
public interface DeviceUpgradeBatchMapper extends BaseMapperX<DeviceUpgradeBatchDO> {

    default List<DeviceUpgradeBatchDO> selectListLatest() {
        return selectList(new LambdaQueryWrapperX<DeviceUpgradeBatchDO>().orderByDesc(DeviceUpgradeBatchDO::getId));
    }

}
