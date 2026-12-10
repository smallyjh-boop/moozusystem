package cn.iocoder.yudao.module.member.controller.admin.vo;

import cn.iocoder.yudao.framework.common.pojo.PageParam;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** 会员分页：手机号按盲索引精确查（不支持模糊），可按标签 / 等级 / 状态筛 */
@Data
@EqualsAndHashCode(callSuper = true)
public class MemberPageReqVO extends PageParam {
    private String countryCallingCode = "86";
    private String mobile;
    private String tag;
    private String levelCode;
    private Integer status;
}
