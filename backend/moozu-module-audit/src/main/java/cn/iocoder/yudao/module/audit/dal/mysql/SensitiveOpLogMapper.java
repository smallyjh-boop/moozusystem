package cn.iocoder.yudao.module.audit.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.audit.dal.dataobject.SensitiveOpLogDO;
import org.apache.ibatis.annotations.Mapper;

import java.time.LocalDate;
import java.util.List;

/** 敏感操作审计（门店级，只追加） */
@Mapper
public interface SensitiveOpLogMapper extends BaseMapperX<SensitiveOpLogDO> {

    default List<SensitiveOpLogDO> selectListByBusinessDate(LocalDate businessDate) {
        return selectList(new LambdaQueryWrapperX<SensitiveOpLogDO>().eq(SensitiveOpLogDO::getBusinessDate, businessDate)
                .orderByAsc(SensitiveOpLogDO::getOccurredAtUtc).orderByAsc(SensitiveOpLogDO::getId));
    }

    default List<SensitiveOpLogDO> selectListByGrantId(Long grantId) {
        return selectList(new LambdaQueryWrapperX<SensitiveOpLogDO>().eq(SensitiveOpLogDO::getGrantId, grantId));
    }

}
