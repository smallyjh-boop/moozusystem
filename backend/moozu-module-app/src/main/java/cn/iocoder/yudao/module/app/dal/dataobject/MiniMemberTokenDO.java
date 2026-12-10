package cn.iocoder.yudao.module.app.dal.dataobject;

import cn.iocoder.yudao.framework.tenant.core.db.TenantBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.time.LocalDateTime;

/** 顾客登录令牌（品牌级）：小程序登录后签发 */
@TableName("moozu_app_member_token")
@Data
@EqualsAndHashCode(callSuper = true)
public class MiniMemberTokenDO extends TenantBaseDO {

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    /** 令牌 SHA-256（十六进制） */
    private String tokenHash;
    private String appId;
    private String openId;
    private String unionId;
    /** 全局账号；手机号授权前为空 */
    private Long accountId;
    /** 本品牌会员；未建档为空 */
    private Long memberId;
    private LocalDateTime expiresAtUtc;
    private Integer revoked;
    private LocalDateTime lastSeenAtUtc;

}
