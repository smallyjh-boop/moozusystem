package cn.iocoder.yudao.module.platform.controller.admin.vo;

import jakarta.validation.constraints.*;
import java.time.LocalDateTime;
import lombok.Data;

/** 品牌归属代理商（分成生效期） */
@Data
public class AgentBindBrandReqVO {

    @NotNull
    private Long agentId;
    @NotNull
    private Long brandTenantId;
    /** 分成比例（万分比），空则用代理商默认值 */
    @Min(0) @Max(10000)
    private Integer commissionBps;
    /** 生效开始（UTC），空则为现在；旧归属在同一时刻结束 */
    private LocalDateTime effectiveFromUtc;

}
