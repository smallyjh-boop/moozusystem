package cn.iocoder.yudao.module.member.controller.admin.vo;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

/** 改资料：只改传了的字段。手机号不能在这里改（换号要重新关联全局账号，后续单独做） */
@Data
public class MemberUpdateReqVO {
    @NotNull private Long id;
    @Size(max = 64) private String nickname;
    private Integer gender;
    /** MM-DD；传空字符串清除 */
    @Size(max = 5) private String birthday;
    /** 手工调整等级；传空字符串降为普通会员 */
    @Size(max = 32) private String levelCode;
    /** 0 正常 1 停用 */
    private Integer status;
}
