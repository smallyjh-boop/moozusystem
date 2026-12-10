package cn.iocoder.yudao.module.pay.channel.wechat;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.module.pay.channel.MoozuChannelModels.MerchantCredential;
import cn.iocoder.yudao.module.pay.framework.MoozuPayProperties;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.util.Map;

/**
 * 一次调用用的微信支付服务商身份（已解析的密钥对象）。来源：全局配置 moozu.pay.wechat.*（私钥 / APIv3 密钥只从环境变量或密钥文件注入）
 * + 子商户配置的加密密钥 JSON 逐项覆盖。toString 不含任何密钥。
 *
 * 子商户密钥 JSON（明文只在内存，入库前 AES-GCM 加密）：
 * <pre>{"mode":"REAL"}                       走真实通道，服务商身份全用全局配置（常见：本平台即服务商）
 * {"mode":"REAL","spMchId":"…","spAppId":"…","merchantSerialNo":"…","privateKey":"-----BEGIN PRIVATE KEY-----…",
 *  "apiV3Key":"…","verifyMode":"PUBLIC_KEY","publicKeyId":"PUB_KEY_ID_…","publicKey":"-----BEGIN PUBLIC KEY-----…"}</pre>
 * 其他内容（模拟通道的 HMAC 密钥字符串、mode=MOCK）一律走模拟通道。
 */
public record WechatPayV3Config(String baseUrl, String spMchId, String spAppId, String merchantSerialNo,
                                PrivateKey privateKey, String apiV3Key, String verifyMode, String publicKeyId,
                                PublicKey publicKey, String refundNotifyBaseUrl, int connectTimeoutMs, int readTimeoutMs,
                                int queryRetries, int micropayPollIntervalMs, int micropayTimeoutSeconds,
                                String profitShareReturnMchId) {

    public static final String MODE_REAL = "REAL";
    public static final String VERIFY_PUBLIC_KEY = "PUBLIC_KEY";
    public static final String VERIFY_PLATFORM_CERT = "PLATFORM_CERT";

    @Override
    public String toString() {
        return "WechatPayV3Config[spMchId=" + spMchId + ", verifyMode=" + verifyMode + ", baseUrl=" + baseUrl + "]";
    }

    /** 子商户配置是否选择了真实通道（密钥是 JSON 且 mode=REAL）；解析不了一律视为模拟 */
    public static boolean isReal(MerchantCredential merchant) {
        Map<String, Object> m = secretJson(merchant);
        return m != null && MODE_REAL.equalsIgnoreCase(String.valueOf(m.get("mode")));
    }

    static Map<String, Object> secretJson(MerchantCredential merchant) {
        if (merchant == null || merchant.secret() == null || !merchant.secret().trim().startsWith("{")) {
            return null;
        }
        try {
            return JsonUtils.parseMap(merchant.secret());
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** 合并全局配置与子商户覆盖项；缺必填项抛 IllegalStateException（消息不含密钥值） */
    public static WechatPayV3Config resolve(MoozuPayProperties.Wechat g, MerchantCredential merchant) {
        Map<String, Object> o = secretJson(merchant);
        if (o == null) {
            o = Map.of();
        }
        String privatePem = pick(o, "privateKey", StrUtil.isNotBlank(g.getPrivateKey()) ? g.getPrivateKey() : readFile(g.getPrivateKeyPath()));
        String publicPem = pick(o, "publicKey", readFile(g.getPublicKeyPath()));
        String verifyMode = pick(o, "verifyMode", g.getVerifyMode());
        String spMchId = pick(o, "spMchId", g.getSpMchId());
        String serial = pick(o, "merchantSerialNo", g.getMerchantSerialNo());
        String apiV3Key = pick(o, "apiV3Key", g.getApiV3Key());
        String publicKeyId = pick(o, "publicKeyId", g.getPublicKeyId());
        require(spMchId, "服务商商户号 spMchId");
        require(serial, "商户证书序列号 merchantSerialNo");
        require(privatePem, "商户 API 私钥");
        require(apiV3Key, "APIv3 密钥");
        if (apiV3Key.getBytes(StandardCharsets.UTF_8).length != 32) {
            throw new IllegalStateException("微信支付 APIv3 密钥长度必须是 32 字节");
        }
        PublicKey publicKey = null;
        if (VERIFY_PUBLIC_KEY.equals(verifyMode)) {
            require(publicKeyId, "微信支付公钥 ID");
            require(publicPem, "微信支付公钥");
            publicKey = WechatPayV3Support.loadPublicKey(publicPem);
        } else if (!VERIFY_PLATFORM_CERT.equals(verifyMode)) {
            throw new IllegalStateException("微信支付验签方式只能是 PUBLIC_KEY / PLATFORM_CERT");
        }
        return new WechatPayV3Config(StrUtil.removeSuffix(g.getBaseUrl(), "/"), spMchId, pick(o, "spAppId", g.getSpAppId()),
                serial, WechatPayV3Support.loadPrivateKey(privatePem), apiV3Key, verifyMode, publicKeyId, publicKey,
                g.getRefundNotifyBaseUrl(), g.getConnectTimeoutMs(), g.getReadTimeoutMs(), g.getQueryRetries(),
                g.getMicropayPollIntervalMs(), g.getMicropayTimeoutSeconds(),
                StrUtil.blankToDefault(pick(o, "profitShareReturnMchId", g.getProfitShareReturnMchId()), spMchId));
    }

    private static String pick(Map<String, Object> o, String key, String fallback) {
        Object v = o.get(key);
        return v == null || StrUtil.isBlank(String.valueOf(v)) ? fallback : String.valueOf(v);
    }

    private static void require(String v, String name) {
        if (StrUtil.isBlank(v)) {
            throw new IllegalStateException("微信支付真实通道缺少配置：" + name);
        }
    }

    private static String readFile(String path) {
        if (StrUtil.isBlank(path)) {
            return null;
        }
        try {
            return Files.readString(Path.of(path), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("读取微信支付密钥文件失败：" + path);
        }
    }

}
