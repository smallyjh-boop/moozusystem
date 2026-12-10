package cn.iocoder.yudao.module.marketing.controller.admin.vo;

import cn.iocoder.yudao.framework.common.pojo.PageParam;
import jakarta.validation.constraints.Size;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 券记录分页（品牌级，全品牌范围，只受租户隔离）。条件都可选：
 * 模板、状态（UNUSED 未使用且未到期 / USED / EXPIRED 已过期（含到期未跑过期任务的）/ REVOKED）、会员、来源、活动、核销门店、券码。
 */
@Data
@EqualsAndHashCode(callSuper = true)
public class MktCouponPageReqVO extends PageParam {
    private Long templateId;
    private String status;
    private Long memberId;
    /** CAMPAIGN / CLAIM / POINTS / RECHARGE / MANUAL */
    private String source;
    private Long campaignId;
    private Long usedStoreId;
    @Size(max = 64)
    private String couponNo;
}
