package cn.iocoder.yudao.module.platform.controller.admin.vo;

import jakarta.validation.constraints.*;
import lombok.Data;

/** 授权 / 拒绝代登录 */
@Data
public class ImpersonationApproveReqVO {

    @NotNull
    private Long id;
    @NotNull
    private Boolean approve;

}
