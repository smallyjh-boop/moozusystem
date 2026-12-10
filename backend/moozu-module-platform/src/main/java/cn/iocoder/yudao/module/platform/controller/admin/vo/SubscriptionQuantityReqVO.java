package cn.iocoder.yudao.module.platform.controller.admin.vo;

import jakarta.validation.constraints.*;
import lombok.Data;

/** 订阅中途增减门店数 / 包房数（按天折算） */
@Data
public class SubscriptionQuantityReqVO {

    @NotNull
    private Long subscriptionId;
    @Min(0) private Integer storeQuota;
    @Min(0) private Integer roomQuota;
    @Min(1) private Integer accountQuota;
    @Min(0) private Integer smsQuota;
    @Min(0) private Integer aiQuota;

}
