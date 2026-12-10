package cn.iocoder.yudao.module.store.dal.dataobject;

import cn.iocoder.yudao.framework.mybatis.core.dataobject.BaseDO;
import cn.iocoder.yudao.framework.tenant.core.aop.TenantIgnore;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** 全局账号与品牌内身份的关联。列名用 link_tenant_id，避免被租户拦截器当成租户列 */
@TableName("moozu_account_link")
@TenantIgnore
@Data
@EqualsAndHashCode(callSuper = true)
public class AccountLinkDO extends BaseDO {
    public static final int USER_TYPE_MEMBER = 1;
    public static final int USER_TYPE_STAFF = 2;

    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private Long accountId;
    private Long linkTenantId;
    private Integer userType;
    private Long userId;
}
