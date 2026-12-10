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

@Mapper
public interface MoozuPayProfitShareMapper extends BaseMapperX<MoozuPayProfitShareDO> {

    default List<MoozuPayProfitShareDO> selectListByOrderId(Long payOrderId) {
        return selectList(MoozuPayProfitShareDO::getPayOrderId, payOrderId);
    }

    @Update("UPDATE moozu_pay_profit_share SET status = 'RETURNED', returned_at_utc = #{now} WHERE id = #{id} AND status = 'SUCCESS'")
    int markReturned(@Param("id") Long id, @Param("now") LocalDateTime now);

}
