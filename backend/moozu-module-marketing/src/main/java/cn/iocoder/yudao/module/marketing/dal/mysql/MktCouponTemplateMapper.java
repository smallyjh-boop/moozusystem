package cn.iocoder.yudao.module.marketing.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.marketing.dal.dataobject.*;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

/** 优惠券模板（品牌级） */
@Mapper
public interface MktCouponTemplateMapper extends BaseMapperX<MktCouponTemplateDO> {

    default MktCouponTemplateDO selectByCode(String code) {
        return selectOne(MktCouponTemplateDO::getCode, code);
    }

    default List<MktCouponTemplateDO> selectListOrdered() {
        return selectList(new LambdaQueryWrapperX<MktCouponTemplateDO>().orderByAsc(MktCouponTemplateDO::getCode));
    }

    /** 发放配额条件原子累加（同时持有模板行锁，串行化同一模板的发券，用于每人限领校验） */
    @Update("UPDATE moozu_mkt_coupon_template SET issued_count = issued_count + 1 "
            + "WHERE id = #{id} AND status = 0 AND (total_quota = 0 OR issued_count < total_quota)")
    int takeQuota(@Param("id") Long id);

}
