package cn.iocoder.yudao.module.device.framework;

import cn.hutool.core.util.NumberUtil;
import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.store.core.util.StoreUtils;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.device.dal.dataobject.DeviceDO;
import cn.iocoder.yudao.module.device.dal.mysql.DeviceMapper;
import jakarta.annotation.Resource;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.device.enums.DeviceErrorCodes.DEVICE_AUTH_FAILED;
import static cn.iocoder.yudao.module.device.enums.DeviceErrorCodes.DEVICE_REVOKED;

/**
 * 设备身份校验（一机一密钥 + HMAC 签名 + nonce 防重放）。
 *
 * <pre>
 * tenant-id        租户（芋道标准请求头；设备接口匿名，靠它确定租户与 RLS）
 * X-Device-Store   门店编号（不用 store-id 头：那个头要求员工登录）
 * X-Device-Id      设备编号
 * X-Device-Ts      时间戳（毫秒）
 * X-Device-Nonce   随机串（16–64 位），时间窗内不可重复
 * X-Device-Sign    见 {@link DeviceCrypto#sign}
 * </pre>
 * 吊销的设备一律拒绝（{@code DEVICE_REVOKED}）。正式方案：mTLS 一机一证（证书指纹、序列号已在表里预留），
 * 证书吊销进 CRL；MQTT 连接认证接 NATS auth callout。
 */
@Component
public class DeviceSignatureVerifier {

    public static final String HEADER_STORE = "X-Device-Store";
    public static final String HEADER_DEVICE = "X-Device-Id";
    public static final String HEADER_TS = "X-Device-Ts";
    public static final String HEADER_NONCE = "X-Device-Nonce";
    public static final String HEADER_SIGN = "X-Device-Sign";

    @Resource
    private DeviceProperties deviceProperties;
    @Resource
    private DeviceMapper deviceMapper;
    @Resource
    private StringRedisTemplate stringRedisTemplate;

    /** 已验证的设备请求 */
    public record VerifiedDevice(Long tenantId, Long storeId, DeviceDO device) {
    }

    public VerifiedDevice verifyHttp(HttpServletRequest request, byte[] body) {
        String storeHeader = request.getHeader(HEADER_STORE);
        String ts = request.getHeader(HEADER_TS);
        if (!NumberUtil.isLong(storeHeader) || !NumberUtil.isLong(ts)) {
            throw exception(DEVICE_AUTH_FAILED, "缺少或格式错误的设备请求头");
        }
        return verify(TenantContextHolder.getTenantId(), Long.valueOf(storeHeader), request.getHeader(HEADER_DEVICE),
                Long.parseLong(ts), request.getHeader(HEADER_NONCE), request.getHeader(HEADER_SIGN),
                request.getMethod(), request.getRequestURI(), body);
    }

    /**
     * 校验签名（HTTP 与 MQTT 共用）。调用方须已在租户上下文中（HTTP 由芋道过滤器按 tenant-id 头设置；MQTT 由主题决定）。
     */
    public VerifiedDevice verify(Long tenantId, Long storeId, String deviceCode, long tsMs, String nonce, String sign,
                                 String method, String uri, byte[] body) {
        if (StrUtil.isBlank(deviceProperties.getMasterKey())) {
            throw exception(DEVICE_AUTH_FAILED, "云端未配置设备主密钥");
        }
        if (tenantId == null || storeId == null) {
            throw exception(DEVICE_AUTH_FAILED, "缺少租户或门店");
        }
        if (StrUtil.isBlank(deviceCode) || deviceCode.length() > 64 || StrUtil.isBlank(nonce) || nonce.length() < 16
                || nonce.length() > 64 || StrUtil.isBlank(sign)) {
            throw exception(DEVICE_AUTH_FAILED, "缺少或格式错误的设备请求头");
        }
        if (Math.abs(System.currentTimeMillis() - tsMs) > deviceProperties.getSignatureSkewMs()) {
            throw exception(DEVICE_AUTH_FAILED, "时间戳超出允许范围");
        }
        DeviceDO device = StoreUtils.execute(storeId, () -> deviceMapper.selectByCode(deviceCode));
        if (device == null) {
            throw exception(DEVICE_AUTH_FAILED, "设备不存在");
        }
        String secret = DeviceCrypto.deriveSecret(deviceProperties.getMasterKey(), tenantId, storeId, deviceCode,
                device.getSecretVersion());
        String expected = DeviceCrypto.sign(secret, deviceCode, storeId, tsMs, nonce, method, uri, body);
        if (!DeviceCrypto.constantTimeEquals(expected, sign)) {
            throw exception(DEVICE_AUTH_FAILED, "签名不正确");
        }
        // 吊销判断放在验签之后：不给未持有密钥的人探测设备状态
        if (device.isRevoked()) {
            throw exception(DEVICE_REVOKED, deviceCode);
        }
        // 签名通过后才登记 nonce（否则伪造请求可以占满 nonce）
        String nonceKey = "moozu:device:nonce:" + tenantId + ":" + storeId + ":" + deviceCode + ":" + nonce;
        Boolean fresh = stringRedisTemplate.opsForValue().setIfAbsent(nonceKey, "1",
                Duration.ofMillis(deviceProperties.getSignatureSkewMs() * 2));
        if (!Boolean.TRUE.equals(fresh)) {
            throw exception(DEVICE_AUTH_FAILED, "请求重放");
        }
        return new VerifiedDevice(tenantId, storeId, device);
    }

}
