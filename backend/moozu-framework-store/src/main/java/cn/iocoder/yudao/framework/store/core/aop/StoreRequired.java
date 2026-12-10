package cn.iocoder.yudao.framework.store.core.aop;

import java.lang.annotation.*;

/**
 * 标注门店级接口：请求必须带 store-id 请求头，否则直接返回 400。
 */
@Target({ElementType.METHOD, ElementType.TYPE})
@Retention(RetentionPolicy.RUNTIME)
@Inherited
@Documented
public @interface StoreRequired {
}
