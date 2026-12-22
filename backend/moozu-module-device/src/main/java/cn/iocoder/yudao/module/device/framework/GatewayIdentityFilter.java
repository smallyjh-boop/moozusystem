package cn.iocoder.yudao.module.device.framework;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.common.enums.UserTypeEnum;
import cn.iocoder.yudao.framework.common.util.servlet.ServletUtils;
import cn.iocoder.yudao.framework.security.core.LoginUser;
import cn.iocoder.yudao.framework.store.core.web.GatewayIdentity;
import cn.iocoder.yudao.framework.web.core.handler.GlobalExceptionHandler;
import cn.iocoder.yudao.framework.web.core.util.WebFrameworkUtils;
import cn.iocoder.yudao.module.device.enums.DeviceType;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.RequestAttributeSecurityContextRepository;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.device.enums.DeviceErrorCodes.DEVICE_AUTH_FAILED;

/**
 * 门店网关身份：网关用自己的设备密钥给每个请求签名（与设备通道同一算法：门店、时间戳、nonce、方法、路径、请求体），
 * 验签通过即以"网关"身份访问本店接口，不需要员工登录令牌（会过期、要人换），吊销设备立即失效。
 *
 * <ul>
 *     <li>只认网关类型的设备；store-id 必须是设备所属门店</li>
 *     <li>带了员工登录令牌的转发请求仍按员工本人鉴权，这里只登记"经哪台网关"（租约校验用）</li>
 *     <li>以网关身份只能访问 {@link #ALLOWED} 里的接口：密钥泄露也到不了会员、报表、配置等接口</li>
 * </ul>
 * 设备通道 /device/channel/** 自己验签（nonce 只能用一次），不经过这里。
 */
@RequiredArgsConstructor
public class GatewayIdentityFilter extends OncePerRequestFilter {

    /** 网关声明以网关身份访问的请求头（值 = 设备编号）。播放盒等设备也用 X-Device-* 签名头但各有自己的密钥，不能碰它们 */
    public static final String HEADER_IDENTITY = "X-Gateway-Identity";

    /** 登录信息里的标记：值为网关设备编号，见 {@link GatewayPermissionService} */
    static final String INFO_KEY_GATEWAY = "moozuGateway";

    private static final String CHANNEL_PREFIX = "/admin-api/device/channel/";

    /** 网关自己会调用的接口（方法 + 路径，精确匹配；网关新增调用要同步加） */
    private static final Set<String> ALLOWED = Set.of(
            "POST /admin-api/edge/lease/acquire", "POST /admin-api/edge/lease/renew", "POST /admin-api/edge/lease/release",
            "POST /admin-api/edge/sync/upload", "GET /admin-api/edge/sync/snapshot",
            "POST /admin-api/trade/session/open", "GET /admin-api/trade/session/get",
            "POST /admin-api/trade/bill/add-item", "POST /admin-api/trade/bill/start-settle", "POST /admin-api/trade/bill/pay",
            "POST /admin-api/service/reservation/deposit/apply",
            "GET /admin-api/clock/item/list", "GET /admin-api/clock/technician/list", "GET /admin-api/clock/board",
            "GET /admin-api/clock/order/get",
            "POST /admin-api/clock/order/dispatch", "POST /admin-api/clock/order/start",
            "POST /admin-api/clock/order/finish", "POST /admin-api/clock/extension/request",
            "POST /admin-api/clock/customer/extension/confirm", "POST /admin-api/clock/rotation/work-status",
            "GET /admin-api/service/store-menu", "GET /admin-api/service/call/active",
            "POST /admin-api/service/order/place", "POST /admin-api/service/call/create", "POST /admin-api/service/call/done",
            "GET /admin-api/store/store/get", "GET /admin-api/store/room/seat-list");

    private final DeviceSignatureVerifier verifier;
    private final GlobalExceptionHandler globalExceptionHandler;
    private final RequestAttributeSecurityContextRepository contextRepository = new RequestAttributeSecurityContextRepository();

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return StrUtil.isBlank(request.getHeader(HEADER_IDENTITY))
                || request.getRequestURI().startsWith(CHANNEL_PREFIX);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        try {
            authenticate(request, response);
        } catch (Throwable ex) {
            ServletUtils.writeJSON(response, globalExceptionHandler.allExceptionHandler(request, ex));
            return;
        }
        chain.doFilter(request, response);
    }

    private void authenticate(HttpServletRequest request, HttpServletResponse response) throws IOException {
        DeviceSignatureVerifier.VerifiedDevice verified =
                verifier.verifyHttp(request, request.getInputStream().readAllBytes());
        if (!DeviceType.GATEWAY.name().equals(verified.device().getDeviceType())) {
            throw exception(DEVICE_AUTH_FAILED, "不是门店网关");
        }
        if (!verified.device().getDeviceCode().equals(request.getHeader(HEADER_IDENTITY))) {
            throw exception(DEVICE_AUTH_FAILED, "网关编号与签名不一致");
        }
        if (!String.valueOf(verified.storeId()).equals(request.getHeader("store-id"))) {
            throw exception(DEVICE_AUTH_FAILED, "网关只能访问所属门店");
        }
        new GatewayIdentity(verified.storeId(), verified.device().getDeviceCode()).bind(request);
        if (StrUtil.isNotBlank(request.getHeader(HttpHeaders.AUTHORIZATION))) {
            return;
        }
        if (!isAllowed(request.getMethod(), request.getRequestURI())) {
            throw exception(DEVICE_AUTH_FAILED, "网关身份不能访问该接口");
        }
        // 操作人记网关的设备编号（雪花号，不会与员工用户编号相同）
        LoginUser gateway = new LoginUser().setId(verified.device().getId()).setUserType(UserTypeEnum.ADMIN.getValue())
                .setTenantId(verified.tenantId())
                .setInfo(Map.of(LoginUser.INFO_KEY_NICKNAME, "门店网关 " + verified.device().getDeviceCode(),
                        INFO_KEY_GATEWAY, verified.device().getDeviceCode()));
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(new UsernamePasswordAuthenticationToken(gateway, null, List.of()));
        // 无会话模式下 Spring Security 从请求属性读取上下文，放进去即视为已登录
        contextRepository.saveContext(context, request, response);
        WebFrameworkUtils.setLoginUserId(request, gateway.getId());
        WebFrameworkUtils.setLoginUserType(request, gateway.getUserType());
    }

    static boolean isAllowed(String method, String uri) {
        return ALLOWED.contains(method.toUpperCase() + " " + uri);
    }

}
