package cn.iocoder.yudao.module.audit.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.audit.dal.dataobject.AiDailyReportDO;
import org.apache.ibatis.annotations.Mapper;

import java.time.LocalDate;
import java.util.List;

/** AI 日报（门店级） */
@Mapper
public interface AiDailyReportMapper extends BaseMapperX<AiDailyReportDO> {

    default AiDailyReportDO selectByBusinessDate(LocalDate businessDate) {
        return selectOne(AiDailyReportDO::getBusinessDate, businessDate);
    }

    default List<AiDailyReportDO> selectListByRange(LocalDate from, LocalDate to) {
        return selectList(new LambdaQueryWrapperX<AiDailyReportDO>()
                .between(AiDailyReportDO::getBusinessDate, from, to)
                .orderByDesc(AiDailyReportDO::getBusinessDate));
    }

}
