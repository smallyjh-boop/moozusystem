package cn.iocoder.yudao.module.store.dal.dataobject;

import cn.iocoder.yudao.framework.mybatis.core.dataobject.BaseDO;
import cn.iocoder.yudao.framework.tenant.core.aop.TenantIgnore;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** 平台级全局账号（不属于任何租户），手机号只存密文和盲索引 */
@TableName("moozu_global_account")
@TenantIgnore
@Data
@EqualsAndHashCode(callSuper = true)
public class GlobalAccountDO extends BaseDO {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private String mobileCipher;
    private String mobileBlindIndex;
    private String countryCallingCode;
    private Integer status;
}
