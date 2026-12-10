package cn.iocoder.yudao.module.member.controller.admin.vo;

import cn.iocoder.yudao.framework.common.pojo.PageParam;
import jakarta.validation.constraints.Size;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 会员分页：手机号按盲索引精确查（不支持模糊）；昵称模糊查（可与手机号同时用，取交集）；可按标签 / 等级 / 状态筛。
 * 结果一律只给脱敏手机号。
 */
@Data
@EqualsAndHashCode(callSuper = true)
public class MemberPageReqVO extends PageParam {
    private String countryCallingCode = "86";
    private String mobile;
    /** 昵称模糊（包含匹配，%、_ 按普通字符处理） */
    @Size(max = 64, message = "昵称最长 64 字")
    private String nickname;
    private String tag;
    private String levelCode;
    private Integer status;
}
