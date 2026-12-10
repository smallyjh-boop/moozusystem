package cn.iocoder.yudao.module.audit.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.audit.dal.dataobject.StoreDailyDimDO;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDate;
import java.util.List;

/** 门店营业日报分维度明细（门店级） */
@Mapper
public interface StoreDailyDimMapper extends BaseMapperX<StoreDailyDimDO> {

    default List<StoreDailyDimDO> selectListByBusinessDate(LocalDate businessDate, String dimType) {
        return selectList(new LambdaQueryWrapperX<StoreDailyDimDO>().eq(StoreDailyDimDO::getBusinessDate, businessDate)
                .eqIfPresent(StoreDailyDimDO::getDimType, dimType)
                .orderByAsc(StoreDailyDimDO::getDimType).orderByDesc(StoreDailyDimDO::getAmount)
                .orderByAsc(StoreDailyDimDO::getDimCode));
    }

    /** 重跑：物理删除本店该营业日的全部维度行（汇总表可由源数据重算），随后重建 */
    @Delete("DELETE FROM moozu_report_store_daily_dim WHERE business_date = #{businessDate}")
    int deleteByBusinessDate(@Param("businessDate") LocalDate businessDate);

}
