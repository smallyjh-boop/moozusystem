package cn.iocoder.yudao.module.audit.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.audit.dal.dataobject.StoreDailyReportDO;
import org.apache.ibatis.annotations.Mapper;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;

/** 门店营业日报汇总（门店级） */
@Mapper
public interface StoreDailyReportMapper extends BaseMapperX<StoreDailyReportDO> {

    default StoreDailyReportDO selectByBusinessDate(LocalDate businessDate) {
        return selectOne(StoreDailyReportDO::getBusinessDate, businessDate);
    }

    default List<StoreDailyReportDO> selectListByRange(LocalDate from, LocalDate to) {
        return selectList(new LambdaQueryWrapperX<StoreDailyReportDO>()
                .between(StoreDailyReportDO::getBusinessDate, from, to)
                .orderByAsc(StoreDailyReportDO::getBusinessDate));
    }

    /**
     * 多门店：按门店编号过滤。调用方必须在 StoreUtils.executeIgnore 下调用，且 storeIds 只能是当前用户可访问的门店
     * （仍受租户隔离与行级安全）。
     */
    default List<StoreDailyReportDO> selectListByStoresAndRange(Collection<Long> storeIds, LocalDate from, LocalDate to) {
        if (storeIds.isEmpty()) {
            return List.of();
        }
        return selectList(new LambdaQueryWrapperX<StoreDailyReportDO>()
                .in(StoreDailyReportDO::getStoreId, storeIds)
                .between(StoreDailyReportDO::getBusinessDate, from, to)
                .orderByAsc(StoreDailyReportDO::getBusinessDate).orderByAsc(StoreDailyReportDO::getStoreId));
    }

}
