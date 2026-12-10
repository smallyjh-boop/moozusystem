package cn.iocoder.yudao.module.roomsvc.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.roomsvc.dal.dataobject.*;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;

/** 挂账单位（品牌级） */
@Mapper
public interface CorpCustomerMapper extends BaseMapperX<CorpCustomerDO> {

    default CorpCustomerDO selectByCode(String code) {
        return selectOne(CorpCustomerDO::getCode, code);
    }

    default List<CorpCustomerDO> selectListOrdered() {
        return selectList(new LambdaQueryWrapperX<CorpCustomerDO>().orderByAsc(CorpCustomerDO::getCode));
    }

    /** 挂账占用额度：条件原子累加，已用 + 金额 不超过额度才成功（并发下不会超额） */
    @Update("UPDATE moozu_svc_corp_customer SET used_amount = used_amount + #{amount} "
            + "WHERE id = #{id} AND status = 0 AND used_amount + #{amount} <= credit_limit AND deleted = 0")
    int occupy(@Param("id") Long id, @Param("amount") long amount);

    /** 还款释放额度：不会减成负数 */
    @Update("UPDATE moozu_svc_corp_customer SET used_amount = used_amount - #{amount} "
            + "WHERE id = #{id} AND used_amount >= #{amount} AND deleted = 0")
    int release(@Param("id") Long id, @Param("amount") long amount);

}
