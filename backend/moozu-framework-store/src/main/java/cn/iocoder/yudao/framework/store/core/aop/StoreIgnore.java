package cn.iocoder.yudao.framework.store.core.aop;

import java.lang.annotation.*;

/**
 * 忽略门店隔离：仅用于品牌级的跨店查询（如品牌报表、会员跨店查询）。
 *
 * 使用者必须自行按"当前用户可访问的门店"过滤（见 StoreAccessChecker#getAccessibleStoreIds）。
 * 新增使用处需在代码审查中说明理由。
 */
@Target({ElementType.METHOD, ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
@Inherited
@Documented
public @interface StoreIgnore {
}
