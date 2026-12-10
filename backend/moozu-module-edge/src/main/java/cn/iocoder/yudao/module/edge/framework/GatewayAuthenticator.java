package cn.iocoder.yudao.module.edge.framework;

import cn.hutool.core.util.StrUtil;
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
 * 网关身份（POC 简化方案）：请求头 + 共享密钥 HMAC-SHA256 签名。
 *
 * <pre>
 * X-Gateway-Id     网关编号
 * X-Gateway-Ts     时间戳（毫秒，网关按云端锚点 + 单调时钟估算）
 * X-Lease-Token    租约 fencing token（获取租约时可为空）
 * X-Gateway-Sign   hex(HMAC-SHA256(secret, gatewayId \n storeId \n leaseToken \n ts \n METHOD \n URI))
 * </pre>
 *
 * 已知不足：不签请求体、无 nonce 防重放（仅靠时间窗）、所有网关共用一个密钥。
 * 正式方案：一机一证 + mTLS（证书可吊销，证书里绑定租户、门店、网关编号），请求体签名与 nonce。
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
        String sign = request.getHeader(HEADER_SIGN);
        if (StrUtil.isBlank(properties.getSharedSecret())) {
            throw exception(GATEWAY_AUTH_FAILED, "云端未配置网关密钥");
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
