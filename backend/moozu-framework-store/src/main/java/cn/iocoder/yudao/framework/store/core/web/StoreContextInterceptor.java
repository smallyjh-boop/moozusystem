package cn.iocoder.yudao.framework.store.core.web;

import cn.hutool.core.util.NumberUtil;
import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants;
import cn.iocoder.yudao.framework.security.core.LoginUser;
import cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils;
import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import cn.iocoder.yudao.framework.store.core.aop.StoreRequired;
import lombok.RequiredArgsConstructor;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception0;

/**
 * 读取请求头 store-id，校验登录用户可访问该门店后写入门店上下文。
 */
@RequiredArgsConstructor
public class StoreContextInterceptor implements HandlerInterceptor {

    public static final String HEADER_STORE_ID = "store-id";

    private final StoreAccessChecker storeAccessChecker;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        StoreContextHolder.clear();
        String header = request.getHeader(HEADER_STORE_ID);
        if (StrUtil.isBlank(header)) {
            if (isStoreRequired(handler)) {
                throw exception0(GlobalErrorCodeConstants.BAD_REQUEST.getCode(), "门店级接口必须带 store-id 请求头");
            }
            return true;
        }
        if (!NumberUtil.isLong(header)) {
            throw exception0(GlobalErrorCodeConstants.BAD_REQUEST.getCode(), "store-id 格式不正确");
        }
        Long storeId = Long.valueOf(header);
        LoginUser loginUser = SecurityFrameworkUtils.getLoginUser();
        if (loginUser == null) {
            throw exception0(GlobalErrorCodeConstants.UNAUTHORIZED.getCode(), "访问门店数据需要先登录");
        }
        if (!storeAccessChecker.canAccess(loginUser.getId(), storeId)) {
            throw exception0(GlobalErrorCodeConstants.FORBIDDEN.getCode(), "您无权访问该门店");
        }
        StoreContextHolder.setStoreId(storeId);
        return true;
    }

    private static boolean isStoreRequired(Object handler) {
        if (!(handler instanceof HandlerMethod method)) {
            return false;
        }
        return method.hasMethodAnnotation(StoreRequired.class)
                || AnnotatedElementUtils.hasAnnotation(method.getBeanType(), StoreRequired.class);
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler, Exception ex) {
        StoreContextHolder.clear();
    }

}
