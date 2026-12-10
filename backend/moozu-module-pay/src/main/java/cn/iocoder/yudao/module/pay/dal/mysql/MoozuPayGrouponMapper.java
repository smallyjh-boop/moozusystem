package cn.iocoder.yudao.module.pay.dal.mysql;

import cn.iocoder.yudao.framework.common.pojo.PageParam;
import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.framework.mybatis.core.mapper.BaseMapperX;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.pay.dal.dataobject.*;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/** 团购核销（门店级） */
@Mapper
public interface MoozuPayGrouponMapper extends BaseMapperX<MoozuPayGrouponDO> {

    default MoozuPayGrouponDO selectByIdempotencyKey(String key) {
        return selectOne(MoozuPayGrouponDO::getIdempotencyKey, key);
    }

    default MoozuPayGrouponDO selectByBillPaymentId(Long paymentId) {
        return selectOne(MoozuPayGrouponDO::getBillPaymentId, paymentId);
    }

    default List<MoozuPayGrouponDO> selectListByBillId(Long billId) {
        return selectList(MoozuPayGrouponDO::getBillId, billId);
    }

    default List<MoozuPayGrouponDO> selectListByBusinessDate(LocalDate date) {
        return selectList(MoozuPayGrouponDO::getBusinessDate, date);
    }

    /** 按平台核销流水号查（对账跨零点归属，E4） */
    default MoozuPayGrouponDO selectByPlatformVerifyId(String platform, String verifyId) {
        return selectFirstOne(new LambdaQueryWrapperX<MoozuPayGrouponDO>().eq(MoozuPayGrouponDO::getPlatform, platform)
                .eq(MoozuPayGrouponDO::getPlatformVerifyId, verifyId));
    }

    default List<MoozuPayGrouponDO> selectListByBusinessDateAndPlatform(LocalDate date, String platform) {
        return selectList(new LambdaQueryWrapperX<MoozuPayGrouponDO>().eq(MoozuPayGrouponDO::getBusinessDate, date)
                .eq(MoozuPayGrouponDO::getPlatform, platform));
    }

    /** 按营业日分页（可选状态、平台），新的在前（B2） */
    default PageResult<MoozuPayGrouponDO> selectPageByBusinessDate(PageParam page, LocalDate date, String status, String platform) {
        return selectPage(page, new LambdaQueryWrapperX<MoozuPayGrouponDO>().eq(MoozuPayGrouponDO::getBusinessDate, date)
                .eqIfPresent(MoozuPayGrouponDO::getStatus, status).eqIfPresent(MoozuPayGrouponDO::getPlatform, platform)
                .orderByDesc(MoozuPayGrouponDO::getCreatedAtUtc).orderByDesc(MoozuPayGrouponDO::getId));
    }

    /** 平台已核销（记核销流水号），仍待入账 */
    @Update("UPDATE moozu_pay_groupon SET platform_verify_id = #{verifyId}, redeemed_at_utc = #{now} "
            + "WHERE id = #{id} AND status = 'REDEEMING'")
    int markVerified(@Param("id") Long id, @Param("verifyId") String verifyId, @Param("now") LocalDateTime now);

    @Update("UPDATE moozu_pay_groupon SET status = 'REDEEMED', bill_payment_id = #{paymentId} WHERE id = #{id} AND status = 'REDEEMING'")
    int markRedeemed(@Param("id") Long id, @Param("paymentId") Long paymentId);

    @Update("UPDATE moozu_pay_groupon SET status = 'FAILED', fail_reason = #{reason} WHERE id = #{id} AND status = 'REDEEMING'")
    int markFailed(@Param("id") Long id, @Param("reason") String reason);

    @Update("UPDATE moozu_pay_groupon SET status = 'REVOKED', revoked_at_utc = #{now} WHERE id = #{id} AND status = 'REDEEMED'")
    int markRevoked(@Param("id") Long id, @Param("now") LocalDateTime now);

}
