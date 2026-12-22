package cn.iocoder.yudao.module.edge.framework;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.store.core.web.GatewayIdentity;
import jakarta.annotation.Resource;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.edge.enums.EdgeErrorCodes.GATEWAY_AUTH_FAILED;

/**
 * 网关身份：请求已由设备模块按一机一密钥验签（{@link GatewayIdentity}，签名含请求体与一次性 nonce，吊销即失效），
 * 这里核对网关编号、门店并取出租约令牌。
 *
 * <pre>
 * X-Gateway-Id     网关编号（= 设备编号）
 * X-Lease-Token    租约 fencing token（获取租约时可为空）
 * </pre>
 *
 * 旧的共享密钥签名（X-Gateway-Ts / X-Gateway-Sign）只为离线演练原型保留：配置了 moozu.edge.shared-secret 才认，
 * 生产不配置（启动安全闸拒绝）。
 */
@Component
public class GatewayAuthenticator {

    public static final String HEADER_GATEWAY_ID = "X-Gateway-Id";
    public static final String HEADER_TS = "X-Gateway-Ts";
    public static final String HEADER_LEASE_TOKEN = "X-Lease-Token";
    public static final String HEADER_SIGN = "X-Gateway-Sign";

    @Resource
    private EdgeProperties properties;

    /** 已验证的网关请求 */
    public record GatewayCall(String gatewayId, Long leaseToken) {
    }

    public static boolean isGatewayRequest(HttpServletRequest request) {
        return StrUtil.isNotBlank(request.getHeader(HEADER_GATEWAY_ID));
    }

    /** 校验签名；失败抛 GATEWAY_AUTH_FAILED */
    public GatewayCall authenticate(HttpServletRequest request, Long storeId) {
        String gatewayId = request.getHeader(HEADER_GATEWAY_ID);
        String ts = request.getHeader(HEADER_TS);
        String token = StrUtil.nullToEmpty(request.getHeader(HEADER_LEASE_TOKEN));
        GatewayIdentity identity = GatewayIdentity.of(request);
        if (identity != null) {
            if (!identity.deviceCode().equals(gatewayId) || !identity.storeId().equals(storeId)) {
                throw exception(GATEWAY_AUTH_FAILED, "网关编号或门店与设备签名不一致");
            }
            try {
                return new GatewayCall(gatewayId, token.isEmpty() ? null : Long.valueOf(token));
            } catch (NumberFormatException e) {
                throw exception(GATEWAY_AUTH_FAILED, "租约令牌格式不正确");
            }
        }
        String sign = request.getHeader(HEADER_SIGN);
        if (StrUtil.isBlank(properties.getSharedSecret())) {
            throw exception(GATEWAY_AUTH_FAILED, "缺少设备签名");
        }
        if (StrUtil.isBlank(gatewayId) || gatewayId.length() > 64 || StrUtil.isBlank(ts) || StrUtil.isBlank(sign)) {
            throw exception(GATEWAY_AUTH_FAILED, "缺少网关请求头");
        }
        long tsMs;
        Long leaseToken = null;
        try {
            tsMs = Long.parseLong(ts);
            if (!token.isEmpty()) {
                leaseToken = Long.parseLong(token);
            }
        } catch (NumberFormatException e) {
            throw exception(GATEWAY_AUTH_FAILED, "时间戳或令牌格式不正确");
        }
        if (Math.abs(System.currentTimeMillis() - tsMs) > properties.getSignatureSkewMs()) {
            throw exception(GATEWAY_AUTH_FAILED, "时间戳超出允许范围");
        }
        String expected = sign(properties.getSharedSecret(), gatewayId, storeId, token, tsMs,
                request.getMethod(), request.getRequestURI());
        if (!MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII),
                sign.toLowerCase().getBytes(StandardCharsets.US_ASCII))) {
            throw exception(GATEWAY_AUTH_FAILED, "签名不正确");
        }
        return new GatewayCall(gatewayId, leaseToken);
    }

    public static String sign(String secret, String gatewayId, Long storeId, String leaseToken, long tsMs,
                              String method, String uri) {
        String text = gatewayId + "\n" + storeId + "\n" + StrUtil.nullToEmpty(leaseToken) + "\n" + tsMs + "\n"
                + method.toUpperCase() + "\n" + uri;
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(text.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

}
