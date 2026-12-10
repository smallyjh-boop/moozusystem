package cn.iocoder.yudao.module.store.controller.admin.vo;

import jakarta.validation.constraints.NotNull;
import lombok.Data;

/** 经营主体启用 / 停用：0 正常 1 停用。停用后不能用于开新店，已在用的门店不受影响 */
@Data
public class LegalEntityStatusReqVO {
    @NotNull(message = "经营主体不能为空")
    private Long id;
    @NotNull(message = "状态不能为空")
    private Integer status;
}
