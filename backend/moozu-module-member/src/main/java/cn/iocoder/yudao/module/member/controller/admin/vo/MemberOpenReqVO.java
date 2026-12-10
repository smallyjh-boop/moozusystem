package cn.iocoder.yudao.module.member.controller.admin.vo;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.Data;

/** 前台开卡：按手机号查找或创建全局账号，再在当前品牌建会员档案（已有则返回已有档案） */
@Data
public class MemberOpenReqVO {
    @Size(max = 8) private String countryCallingCode = "86";
    @NotBlank @Size(max = 20) private String mobile;
    @Size(max = 64) private String nickname;
    /** 0 未知 1 男 2 女 */
    private Integer gender;
    /** MM-DD */
    @Size(max = 5) private String birthday;
    /** FRONT_DESK（默认）/ MINI_APP / GROUP_BUY / MIGRATION */
    private String source;
}
