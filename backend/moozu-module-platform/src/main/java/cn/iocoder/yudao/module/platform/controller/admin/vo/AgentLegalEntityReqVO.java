package cn.iocoder.yudao.module.platform.controller.admin.vo;

import cn.iocoder.yudao.module.store.controller.admin.vo.LegalEntitySaveReqVO;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import lombok.Data;

/** 代理商实施：为名下品牌登记经营主体 */
@Data
public class AgentLegalEntityReqVO {

    @NotNull
    private Long brandTenantId;
    @NotNull @Valid
    private LegalEntitySaveReqVO entity;

}
