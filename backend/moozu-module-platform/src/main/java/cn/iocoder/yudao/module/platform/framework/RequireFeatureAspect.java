package cn.iocoder.yudao.module.platform.framework;

import cn.iocoder.yudao.module.platform.api.entitlement.EntitlementApi;
import cn.iocoder.yudao.module.platform.api.entitlement.RequireFeature;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.springframework.core.annotation.AnnotationUtils;

/**
 * {@link RequireFeature} 切面：方法上的注解优先，其次类上的注解；要求的功能必须全部开通。
 */
@Aspect
public class RequireFeatureAspect {

    private final EntitlementApi entitlementApi;

    public RequireFeatureAspect(EntitlementApi entitlementApi) {
        this.entitlementApi = entitlementApi;
    }

    @Around("@within(cn.iocoder.yudao.module.platform.api.entitlement.RequireFeature) "
            + "|| @annotation(cn.iocoder.yudao.module.platform.api.entitlement.RequireFeature)")
    public Object around(ProceedingJoinPoint joinPoint) throws Throwable {
        RequireFeature annotation = resolve(joinPoint);
        if (annotation != null) {
            for (String feature : annotation.value()) {
                entitlementApi.checkFeature(feature);
            }
        }
        return joinPoint.proceed();
    }

    static RequireFeature resolve(ProceedingJoinPoint joinPoint) {
        MethodSignature signature = (MethodSignature) joinPoint.getSignature();
        RequireFeature onMethod = AnnotationUtils.findAnnotation(signature.getMethod(), RequireFeature.class);
        if (onMethod != null) {
            return onMethod;
        }
        return AnnotationUtils.findAnnotation(joinPoint.getTarget().getClass(), RequireFeature.class);
    }

}
