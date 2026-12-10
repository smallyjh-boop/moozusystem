package cn.iocoder.yudao.module.platform.controller.admin.vo;

import jakarta.validation.constraints.*;
import lombok.Data;

/** 绑定代理商账号（平台租户下的用户） */
@Data
public class AgentBindUserReqVO {

    @NotNull
    private Long agentId;
    @NotNull
    private Long userId;

}
