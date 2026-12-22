package cn.iocoder.yudao.framework.store.core.web;

import jakarta.servlet.http.HttpServletRequest;

/**
 * 本次请求已验签的门店网关（设备密钥逐请求签名，由设备模块的过滤器写入请求属性）。
 * 放在公共层：设备模块负责验签，租约模块据此认网关，两边互不依赖。
 */
public record GatewayIdentity(Long storeId, String deviceCode) {

    private static final String ATTRIBUTE = GatewayIdentity.class.getName();

    public static GatewayIdentity of(HttpServletRequest request) {
        return (GatewayIdentity) request.getAttribute(ATTRIBUTE);
    }

    public void bind(HttpServletRequest request) {
        request.setAttribute(ATTRIBUTE, this);
    }

}
