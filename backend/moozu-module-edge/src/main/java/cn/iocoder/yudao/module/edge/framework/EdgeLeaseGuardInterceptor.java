package cn.iocoder.yudao.module.edge.framework;

import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.module.edge.service.StoreLeaseService;
import cn.iocoder.yudao.module.trade.service.TradeOrigin;
import jakarta.annotation.Resource;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.util.UrlPathHelper;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.edge.enums.EdgeErrorCodes.STORE_LEASE_HELD_BY_GATEWAY;

/**
 * 门店写命令的租约守卫（统一在这里检查，不散落到各个接口方法）。
 *
 * 作用于 {@link EdgeProperties#getGuardedPathPrefixes()} 下的 POST 请求（开台、加单、转房、并房、结账、收款……），
 * 必须排在门店上下文拦截器之后（门店已校验）：
 * <ul>
 *   <li>非网关来源（收银台直连云端、顾客 4G 扫码）：租约在网关且未过期 → 拒绝（门店离线营业中，请到前台）；
 *       配置 {@link EdgeProperties#getStaffWriteFreshMs()} 大于 0 时，网关心跳新鲜（门店在线）则放行</li>
 *   <li>网关来源（带 X-Gateway-* 请求头）：校验签名，并要求带当前 fencing token；旧令牌拒绝（防旧网关脑裂）。
 *       通过后把写入来源标记为 GATEWAY</li>
 * </ul>
 * 已知不足：检查与业务写入不在同一事务，租约在两者之间易主时有极小窗口（见 gateway-poc/README.md）。
 */
@Component
public class EdgeLeaseGuardInterceptor implements HandlerInterceptor {

    @Resource
    private EdgeProperties properties;
    @Resource
    private StoreLeaseService leaseService;
    @Resource
    private GatewayAuthenticator authenticator;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        TradeOrigin.clear();
        if (!"POST".equalsIgnoreCase(request.getMethod()) || !isGuarded(UrlPathHelper.defaultInstance.getPathWithinApplication(request))) {
            return true;
        }
        Long storeId = StoreContextHolder.getStoreId();
        if (storeId == null) {
            return true; // 非门店级写命令（门店级接口缺 store-id 已被门店拦截器拒绝）
        }
        if (!GatewayAuthenticator.isGatewayRequest(request)) {
            long fresh = properties.getStaffWriteFreshMs();
            if (fresh > 0 ? leaseService.isGatewayOffline(fresh) : leaseService.isGatewayActive()) {
                throw exception(STORE_LEASE_HELD_BY_GATEWAY);
            }
            return true;
        }
        GatewayAuthenticator.GatewayCall call = authenticator.authenticate(request, storeId);
        leaseService.checkGatewayToken(call.gatewayId(), call.leaseToken());
        TradeOrigin.set(TradeOrigin.GATEWAY);
        return true;
    }

    @Override
    public void afterCompletion(HttpServletRequest request, HttpServletResponse response, Object handler,
                                Exception ex) {
        TradeOrigin.clear();
    }

    private boolean isGuarded(String uri) {
        for (String prefix : properties.getGuardedPathPrefixes()) {
            if (uri.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

}
