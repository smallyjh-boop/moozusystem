package cn.iocoder.yudao.module.platform.api.entitlement;

import java.lang.annotation.*;

/**
 * 接口层功能开关校验（权益，不只是菜单隐藏）：当前品牌的订阅没有开通该功能时，接口直接拒绝（错误码 1_130_000_001）。
 *
 * 可标在 Controller 类或方法上（方法优先）。平台租户不受限。功能键见 {@link FeatureKeys}。
 * 用法（主线让钟房、点歌等模块逐步加）：
 * <pre>
 * &#64;RequireFeature(FeatureKeys.CLOCK)
 * public class ClockController { ... }
 * </pre>
 * 没法改代码的老接口，也可以用配置 moozu.platform.entitlement.path-features 按接口前缀映射功能键。
 */
@Target({ElementType.TYPE, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
@Documented
public @interface RequireFeature {

    /** 需要的功能键（多个时须全部开通） */
    String[] value();

}
