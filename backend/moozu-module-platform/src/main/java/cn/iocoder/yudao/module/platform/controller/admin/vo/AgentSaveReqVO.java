package cn.iocoder.yudao.module.platform.controller.admin.vo;

import jakarta.validation.constraints.*;
import lombok.Data;

/** 代理商保存 */
@Data
public class AgentSaveReqVO {

    private Long id;
    @NotBlank @Size(max = 32)
    private String code;
    @NotBlank
    private String name;
    private String contactName;
    private String contactMobile;
    @NotNull @Min(0) @Max(10000)
    private Integer defaultCommissionBps = 0;
    private Boolean canImplement = true;
    private Integer status = 0;

}
