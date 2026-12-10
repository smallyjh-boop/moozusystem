package cn.iocoder.yudao.framework.store.core.aop;

import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;

@Aspect
public class StoreIgnoreAspect {

    @Around("@within(cn.iocoder.yudao.framework.store.core.aop.StoreIgnore)"
            + " || @annotation(cn.iocoder.yudao.framework.store.core.aop.StoreIgnore)")
    public Object around(ProceedingJoinPoint joinPoint) throws Throwable {
        boolean oldIgnore = StoreContextHolder.isIgnore();
        try {
            StoreContextHolder.setIgnore(true);
            return joinPoint.proceed();
        } finally {
            StoreContextHolder.setIgnore(oldIgnore);
        }
    }

}
