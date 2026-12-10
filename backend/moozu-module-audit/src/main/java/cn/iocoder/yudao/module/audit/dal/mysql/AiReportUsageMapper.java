package cn.iocoder.yudao.module.audit.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.audit.dal.dataobject.AiReportUsageDO;
import org.apache.ibatis.annotations.Mapper;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;

/** AI 日报大模型用量（门店级，只追加） */
@Mapper
public interface AiReportUsageMapper extends BaseMapperX<AiReportUsageDO> {

    /** 当前门店某营业日的逐次记录（新的在前） */
    default List<AiReportUsageDO> selectListByBusinessDate(LocalDate businessDate) {
        return selectList(new LambdaQueryWrapperX<AiReportUsageDO>()
                .eq(AiReportUsageDO::getBusinessDate, businessDate)
                .orderByDesc(AiReportUsageDO::getCreatedAtUtc));
    }

    /** 多门店区间（调用方在 StoreUtils.executeIgnore 内调用，并已按可访问门店限定 storeIds） */
    default List<AiReportUsageDO> selectListByStoresAndRange(Collection<Long> storeIds, LocalDate from, LocalDate to) {
        if (storeIds.isEmpty()) {
            return List.of();
        }
        return selectList(new LambdaQueryWrapperX<AiReportUsageDO>()
                .in(AiReportUsageDO::getStoreId, storeIds)
                .between(AiReportUsageDO::getBusinessDate, from, to)
                .orderByAsc(AiReportUsageDO::getBusinessDate).orderByAsc(AiReportUsageDO::getStoreId));
    }

}
