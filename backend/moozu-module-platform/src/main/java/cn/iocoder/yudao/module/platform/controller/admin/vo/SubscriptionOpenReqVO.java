package cn.iocoder.yudao.module.platform.controller.admin.vo;

import jakarta.validation.constraints.*;
import lombok.Data;

/** 开通品牌订阅 */
@Data
public class SubscriptionOpenReqVO {

    @NotNull(message = "品牌不能为空")
    private Long brandTenantId;
    @NotNull(message = "套餐不能为空")
    private Long planId;
    /** MONTH / YEAR */
    @NotBlank
    private String billingCycle = "MONTH";
    /** 是否先试用（套餐有试用天数时） */
    private Boolean trial = true;
    /** 不试用时：首期账单是否直接登记为已付（线下已收款） */
    private Boolean markFirstBillPaid = false;
    private String payRef;
    /** 购买的门店数 / 包房数等，空则用套餐默认值 */
    @Min(0) private Integer storeQuota;
    @Min(0) private Integer roomQuota;
    @Min(1) private Integer accountQuota;
    @Min(0) private Integer smsQuota;
    @Min(0) private Integer aiQuota;

}
