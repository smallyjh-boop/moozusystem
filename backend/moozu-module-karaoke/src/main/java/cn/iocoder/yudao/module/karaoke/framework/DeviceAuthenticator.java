package cn.iocoder.yudao.module.karaoke.framework;

import cn.hutool.core.util.NumberUtil;
import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.store.core.util.StoreUtils;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.karaoke.dal.dataobject.KaraokeDeviceDO;
import cn.iocoder.yudao.module.karaoke.dal.mysql.KaraokeDeviceMapper;
import cn.iocoder.yudao.module.store.service.store.BusinessDayUtils;
import jakarta.annotation.Resource;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.karaoke.enums.KaraokeErrorCodes.*;

/**
 * 播放盒身份：独立的"一机一密钥"签名（不复用 edge 模块的网关共享密钥）。
 *
 * <pre>
 * tenant-id        租户（芋道标准请求头；匿名接口靠它确定租户与 RLS）
 * X-Device-Store   门店编号（不用 store-id 头：那个头要求登录员工）
 * X-Device-Id      设备编号
 * X-Device-Ts      时间戳（毫秒）
 * X-Device-Nonce   随机串（16–64 位），时间窗内不可重复（Redis 记录，防重放）
 * X-Device-Sign    hex(HMAC-SHA256(设备密钥, 设备编号 \n 门店 \n ts \n nonce \n METHOD \n URI \n hex(SHA256(请求体))))
 * 设备密钥 = hex(HMAC-SHA256(主密钥, "karaoke-device|租户|门店|设备编号|密钥版本"))
 * </pre>
 *
 * 取舍：edge 网关用全店共享密钥 + 登录令牌，播放盒数量多（每个包房一台）、装在顾客可接触的包房里，
 * 必须一机一密钥、可单独吊销（停用或轮换版本），且不能要求员工登录；派生密钥不入库，数据库泄露也拿不到设备密钥。
 * 比 edge 多签了请求体和 nonce。正式方案：一机一证 + mTLS，接 NATS/MQTT 后用 MQTT 连接认证（TODO）。
 */
@Component
public class DeviceAuthenticator {

    public static final String HEADER_STORE = "X-Device-Store";
    public static final String HEADER_DEVICE = "X-Device-Id";
    public static final String HEADER_TS = "X-Device-Ts";
    public static final String HEADER_NONCE = "X-Device-Nonce";
    public static final String HEADER_SIGN = "X-Device-Sign";

    private static final Duration TOUCH_INTERVAL = Duration.ofSeconds(30);

    @Resource
    private KaraokeProperties properties;
    @Resource
    private KaraokeDeviceMapper karaokeDeviceMapper;
    @Resource
    private StringRedisTemplate stringRedisTemplate;

    /** 已认证的播放盒 */
    public record DeviceCall(Long storeId, KaraokeDeviceDO device) {
    }

    public DeviceCall authenticate(HttpServletRequest request, byte[] body) {
        if (StrUtil.isBlank(properties.getDeviceMasterKey())) {
            throw exception(DEVICE_AUTH_FAILED, "云端未配置播放盒主密钥");
        }
        String storeHeader = request.getHeader(HEADER_STORE);
        String code = request.getHeader(HEADER_DEVICE);
        String ts = request.getHeader(HEADER_TS);
        String nonce = request.getHeader(HEADER_NONCE);
        String sign = request.getHeader(HEADER_SIGN);
        if (!NumberUtil.isLong(storeHeader) || StrUtil.isBlank(code) || code.length() > 64 || !NumberUtil.isLong(ts)
                || StrUtil.isBlank(nonce) || nonce.length() < 16 || nonce.length() > 64 || StrUtil.isBlank(sign)) {
            throw exception(DEVICE_AUTH_FAILED, "缺少或格式错误的设备请求头");
        }
        Long tenantId = TenantContextHolder.getTenantId();
        if (tenantId == null) {
            throw exception(DEVICE_AUTH_FAILED, "缺少租户");
        }
        long tsMs = Long.parseLong(ts);
        if (Math.abs(System.currentTimeMillis() - tsMs) > properties.getSignatureSkewMs()) {
            throw exception(DEVICE_AUTH_FAILED, "时间戳超出允许范围");
        }
        Long storeId = Long.valueOf(storeHeader);
        KaraokeDeviceDO device = StoreUtils.execute(storeId, () -> karaokeDeviceMapper.selectByCode(code));
        if (device == null) {
            throw exception(DEVICE_CREDENTIAL_INVALID);
        }
        String secret = deriveSecret(properties.getDeviceMasterKey(), tenantId, storeId, code, device.getSecretVersion());
        String expected = sign(secret, code, storeId, tsMs, nonce, request.getMethod(), request.getRequestURI(), body);
        if (!MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII),
                sign.toLowerCase().getBytes(StandardCharsets.US_ASCII))) {
            // 密钥不对（轮换后的旧密钥、错填）：播放盒应停止同步、提示重新绑定
            throw exception(DEVICE_CREDENTIAL_INVALID);
        }
        // 验签通过后才告诉对方"已停用"（不给未持有密钥的人探测设备状态）
        if (device.getStatus() == null || device.getStatus() != KaraokeDeviceDO.STATUS_ENABLED) {
            throw exception(DEVICE_REVOKED);
        }
        // 签名通过后才登记 nonce（否则伪造请求可以占满 nonce）
        String nonceKey = "moozu:karaoke:nonce:" + tenantId + ":" + storeId + ":" + code + ":" + nonce;
        Boolean fresh = stringRedisTemplate.opsForValue().setIfAbsent(nonceKey, "1",
                Duration.ofMillis(properties.getSignatureSkewMs() * 2));
        if (!Boolean.TRUE.equals(fresh)) {
            throw exception(DEVICE_AUTH_FAILED, "请求重放");
        }
        Instant now = Instant.now();
        StoreUtils.execute(storeId, () -> karaokeDeviceMapper.touch(device.getId(), BusinessDayUtils.utc(now),
                BusinessDayUtils.utc(now.minus(TOUCH_INTERVAL))));
        return new DeviceCall(storeId, device);
    }

    public static String deriveSecret(String masterKey, Long tenantId, Long storeId, String deviceCode, int secretVersion) {
        return hmacHex(masterKey, "karaoke-device|" + tenantId + "|" + storeId + "|" + deviceCode + "|" + secretVersion);
    }

    public static String sign(String secret, String deviceCode, Long storeId, long tsMs, String nonce,
                              String method, String uri, byte[] body) {
        String text = deviceCode + "\n" + storeId + "\n" + tsMs + "\n" + nonce + "\n" + method.toUpperCase() + "\n"
                + uri + "\n" + sha256Hex(body == null ? new byte[0] : body);
        return hmacHex(secret, text);
    }

    static String sha256Hex(byte[] data) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String hmacHex(String key, String text) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(text.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

}
