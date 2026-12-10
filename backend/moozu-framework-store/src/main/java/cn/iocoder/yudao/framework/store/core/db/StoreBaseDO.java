package cn.iocoder.yudao.framework.store.core.db;

import cn.iocoder.yudao.framework.tenant.core.db.TenantBaseDO;
import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.TableField;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 门店级数据的基类：表必须有 tenant_id、store_id 两列。
 *
 * store_id 永远由 {@link StoreDatabaseInterceptor} 从门店上下文写入，实体上设置的值不会进入 INSERT / UPDATE，
 * 这样即使业务代码填错门店，也无法写到别的门店。
 */
@Data
@EqualsAndHashCode(callSuper = true)
public abstract class StoreBaseDO extends TenantBaseDO {

    @TableField(insertStrategy = FieldStrategy.NEVER, updateStrategy = FieldStrategy.NEVER)
    private Long storeId;

}
