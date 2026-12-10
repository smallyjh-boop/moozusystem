package cn.iocoder.yudao.module.platform.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.module.platform.dal.dataobject.UsageDailyDO;
import org.apache.ibatis.annotations.Mapper;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;

import java.time.LocalDate;
import java.util.List;

@Mapper
public interface UsageDailyMapper extends BaseMapperX<UsageDailyDO> {

    default UsageDailyDO selectByBrandAndDate(Long brandTenantId, LocalDate date) {
        return selectOne(UsageDailyDO::getBrandTenantId, brandTenantId, UsageDailyDO::getUsageDate, date);
    }

    /** [from − 400 天, to) 的快照（含窗口开始前最近的一份，供"沿用前一天"） */
    default List<UsageDailyDO> selectListForWindow(Long brandTenantId, LocalDate from, LocalDate to) {
        return selectList(new LambdaQueryWrapperX<UsageDailyDO>().eq(UsageDailyDO::getBrandTenantId, brandTenantId)
                .ge(UsageDailyDO::getUsageDate, from.minusDays(400)).lt(UsageDailyDO::getUsageDate, to)
                .orderByAsc(UsageDailyDO::getUsageDate));
    }

}
