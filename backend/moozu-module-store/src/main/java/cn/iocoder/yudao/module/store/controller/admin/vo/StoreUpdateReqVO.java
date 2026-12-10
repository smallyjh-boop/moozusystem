package cn.iocoder.yudao.module.store.controller.admin.vo;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

import java.time.LocalTime;

@Data
public class StoreUpdateReqVO {
    @NotNull
    private Long id;
    @NotBlank
    private String name;
    private Integer status;
    private String timezone;
    private String locale;
    private LocalTime businessDayCutover;
    @Min(1)
    private Integer roomQuota;
    /** 绑定的房费规则编号 */
    private String roomPricingRuleId;
    private String address;
    private String contactPhone;
}
