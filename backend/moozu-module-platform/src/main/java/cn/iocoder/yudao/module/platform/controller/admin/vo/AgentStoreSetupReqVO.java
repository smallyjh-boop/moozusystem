package cn.iocoder.yudao.module.platform.controller.admin.vo;

import cn.iocoder.yudao.module.store.controller.admin.vo.StoreSetupReqVO;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import lombok.Data;

/** 代理商实施：为名下品牌开通门店 */
@Data
public class AgentStoreSetupReqVO {

    @NotNull
    private Long brandTenantId;
    @NotNull @Valid
    private StoreSetupReqVO setup;

}
