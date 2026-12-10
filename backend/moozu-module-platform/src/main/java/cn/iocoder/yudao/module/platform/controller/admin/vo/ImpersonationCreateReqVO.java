package cn.iocoder.yudao.module.platform.controller.admin.vo;

import jakarta.validation.constraints.*;
import lombok.Data;

/** 申请代登录排障 */
@Data
public class ImpersonationCreateReqVO {

    @NotNull(message = "品牌不能为空")
    private Long brandTenantId;
    @NotBlank(message = "排障原因不能为空")
    @Size(max = 255)
    private String reason;
    /** 限时（分钟），空则默认 30 */
    @Min(1)
    private Integer durationMinutes;

}
