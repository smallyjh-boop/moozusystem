package cn.iocoder.yudao.module.platform.controller.admin.vo;

import jakarta.validation.constraints.*;
import java.util.ArrayList;
import java.util.List;
import lombok.Data;

/** 套餐权益保存 */
@Data
public class PlanSaveReqVO {

    private Long id;
    @NotBlank(message = "套餐编码不能为空")
    @Size(max = 32)
    private String code;
    @NotBlank(message = "套餐名称不能为空")
    private String name;
    /** 关联的芋道租户套餐（菜单） */
    private Long tenantPackageId;
    /** 功能开关（feature key） */
    private List<String> features = new ArrayList<>();
    @Min(0) private Integer quotaStores;
    @Min(0) private Integer quotaRooms;
    @Min(0) private Integer quotaAccounts;
    @Min(0) private Integer quotaSms;
    @Min(0) private Integer quotaAiCalls;
    @NotBlank @Pattern(regexp = "^[A-Z]{3}$")
    private String currency = "CNY";
    @NotNull @Min(0) private Long monthlyBasePrice = 0L;
    @NotNull @Min(0) private Long monthlyStorePrice = 0L;
    @NotNull @Min(0) private Long monthlyRoomPrice = 0L;
    @NotNull @Min(0) private Long monthlyRoomOveragePrice = 0L;
    @NotNull @Min(0) private Long smsOveragePrice = 0L;
    @NotNull @Min(0) private Long aiOveragePrice = 0L;
    @NotNull @Min(1) @Max(12) private Integer yearlyMonthsCharged = 10;
    @NotNull @Min(0) @Max(365) private Integer trialDays = 0;
    @NotNull @Min(0) @Max(90) private Integer graceDays = 7;
    private Integer status = 0;

}
