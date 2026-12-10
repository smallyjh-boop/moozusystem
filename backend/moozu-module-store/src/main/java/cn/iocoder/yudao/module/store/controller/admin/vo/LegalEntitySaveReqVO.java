package cn.iocoder.yudao.module.store.controller.admin.vo;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import lombok.Data;

@Data
public class LegalEntitySaveReqVO {
    private Long id;
    @NotBlank(message = "主体名称不能为空")
    private String name;
    @NotNull(message = "主体类型不能为空")
    private Integer entityType;
    private String creditCode;
    @Pattern(regexp = "^[A-Z]{2}$", message = "国家代码须为 ISO 3166-1 两位大写字母")
    private String countryCode = "CN";
    private String merchantNo;
}
