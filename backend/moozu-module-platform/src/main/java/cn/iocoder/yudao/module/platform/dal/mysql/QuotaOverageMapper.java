package cn.iocoder.yudao.module.platform.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.module.platform.dal.dataobject.QuotaOverageDO;
import org.apache.ibatis.annotations.Mapper;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;

import java.util.List;

@Mapper
public interface QuotaOverageMapper extends BaseMapperX<QuotaOverageDO> {

    default List<QuotaOverageDO> selectRecent() {
        return selectListLimitN(new LambdaQueryWrapperX<QuotaOverageDO>().orderByDesc(QuotaOverageDO::getOccurredAtUtc), 200);
    }

}
