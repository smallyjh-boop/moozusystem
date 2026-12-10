package cn.iocoder.yudao.module.store.dal.dataobject;

import cn.iocoder.yudao.framework.tenant.core.db.TenantBaseDO;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** 品牌级配置值（配置注册表的品牌层；未设置则用平台默认值） */
@TableName("moozu_config_brand")
@Data
@EqualsAndHashCode(callSuper = true)
public class BrandConfigDO extends TenantBaseDO {
    @TableId(type = IdType.ASSIGN_ID)
    private Long id;
    private String configKey;
    /** 统一存字符串，按注册表登记的类型解析 */
    private String configValue;
}
