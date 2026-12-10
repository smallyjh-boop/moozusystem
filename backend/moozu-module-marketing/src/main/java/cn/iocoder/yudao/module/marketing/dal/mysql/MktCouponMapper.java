package cn.iocoder.yudao.module.marketing.dal.mysql;

import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.marketing.dal.dataobject.*;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

/** 会员优惠券（品牌级） */
@Mapper
public interface MktCouponMapper extends BaseMapperX<MktCouponDO> {

    default MktCouponDO selectByIdempotencyKey(String key) {
        return selectOne(MktCouponDO::getIdempotencyKey, key);
    }

    default MktCouponDO selectByCouponNo(String couponNo) {
        return selectOne(MktCouponDO::getCouponNo, couponNo);
    }

    default List<MktCouponDO> selectListByMember(Long memberId) {
        return selectList(new LambdaQueryWrapperX<MktCouponDO>()
                .eq(MktCouponDO::getMemberId, memberId).orderByDesc(MktCouponDO::getId));
    }

    default Long countByTemplateAndMember(Long templateId, Long memberId) {
        return selectCount(new LambdaQueryWrapperX<MktCouponDO>()
                .eq(MktCouponDO::getTemplateId, templateId).eq(MktCouponDO::getMemberId, memberId));
    }

    default List<MktCouponDO> selectListByCampaign(Long campaignId) {
        return selectList(MktCouponDO::getCampaignId, campaignId);
    }

    /** 到期仍未使用（过期任务分批） */
    default List<MktCouponDO> selectExpired(LocalDateTime nowUtc) {
        return selectList(new LambdaQueryWrapperX<MktCouponDO>().eq(MktCouponDO::getStatus, MktCouponDO.UNUSED)
                .le(MktCouponDO::getExpiresAtUtc, nowUtc).orderByAsc(MktCouponDO::getId).last("LIMIT 500"));
    }

    /** 核销：只有未使用且未过期的券能成功（并发核销同一张券只有一个成功） */
    @Update("UPDATE moozu_mkt_coupon SET status = 'USED', used_bill_id = #{billId}, used_store_id = #{storeId}, "
            + "used_at_utc = #{now}, discount_amount = #{amount} "
            + "WHERE id = #{id} AND status = 'UNUSED' AND expires_at_utc > #{now}")
    int use(@Param("id") Long id, @Param("billId") Long billId, @Param("storeId") Long storeId,
            @Param("now") LocalDateTime nowUtc, @Param("amount") long amount);

    /** 归还（取消结账 / 撤销抵扣）：只归还由该账单核销的券 */
    @Update("UPDATE moozu_mkt_coupon SET status = 'UNUSED', used_bill_id = NULL, used_store_id = NULL, used_at_utc = NULL, "
            + "discount_amount = 0 WHERE id = #{id} AND status = 'USED' AND used_bill_id = #{billId}")
    int release(@Param("id") Long id, @Param("billId") Long billId);

    @Update("UPDATE moozu_mkt_coupon SET status = 'EXPIRED' WHERE id = #{id} AND status = 'UNUSED' AND expires_at_utc <= #{now}")
    int expire(@Param("id") Long id, @Param("now") LocalDateTime nowUtc);

    @Update("UPDATE moozu_mkt_coupon SET status = 'REVOKED' WHERE id = #{id} AND status = 'UNUSED'")
    int revoke(@Param("id") Long id);

}
