package cn.iocoder.yudao.module.marketing.dal.mysql;

import cn.iocoder.yudao.framework.common.pojo.PageParam;
import cn.iocoder.yudao.framework.common.pojo.PageResult;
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

    /**
     * 券记录分页（品牌级，租户条件由拦截器追加）。status 按"实际状态"过滤：
     * UNUSED = 未使用且未到期；EXPIRED = 已标记过期，或未使用但已到期（过期任务还没跑）；USED / REVOKED 按列值。
     */
    default PageResult<MktCouponDO> selectPage(PageParam page, Long templateId, String status, Long memberId,
                                               String source, Long campaignId, Long usedStoreId, String couponNo,
                                               LocalDateTime nowUtc) {
        LambdaQueryWrapperX<MktCouponDO> query = new LambdaQueryWrapperX<MktCouponDO>();
        query.eqIfPresent(MktCouponDO::getTemplateId, templateId)
                .eqIfPresent(MktCouponDO::getMemberId, memberId)
                .eqIfPresent(MktCouponDO::getSource, source)
                .eqIfPresent(MktCouponDO::getCampaignId, campaignId)
                .eqIfPresent(MktCouponDO::getUsedStoreId, usedStoreId)
                .eqIfPresent(MktCouponDO::getCouponNo, couponNo);
        if (MktCouponDO.UNUSED.equals(status)) {
            query.eq(MktCouponDO::getStatus, MktCouponDO.UNUSED).gt(MktCouponDO::getExpiresAtUtc, nowUtc);
        } else if (MktCouponDO.EXPIRED.equals(status)) {
            query.and(w -> w.eq(MktCouponDO::getStatus, MktCouponDO.EXPIRED)
                    .or(x -> x.eq(MktCouponDO::getStatus, MktCouponDO.UNUSED).le(MktCouponDO::getExpiresAtUtc, nowUtc)));
        } else if (status != null) {
            query.eq(MktCouponDO::getStatus, status);
        }
        return selectPage(page, query.orderByDesc(MktCouponDO::getId));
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
