package cn.iocoder.yudao.module.pay.channel.alipay;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 支付宝服务商（ISV）通道配置（moozu.pay.alipay.*）。
 * <p>
 * 服务商级（本平台一个第三方应用）：应用 ID、应用私钥、支付宝公钥或三张证书 —— 只能经环境变量 / 密钥管理注入
 * （application.yaml 里写成 ${MOOZU_ALIPAY_PRIVATE_KEY:} 这类占位），绝不写进代码和仓库。
 * 子商户级（每个品牌 / 门店）：在收银"子商户配置"里填 子商户号 = 商户 PID（2088 开头），
 * 密钥 = 商户授权令牌 app_auth_token（AES-256-GCM 加密落库），下单 / 查询 / 退款都带它代商户调用。
 */
@Data
@ConfigurationProperties(prefix = "moozu.pay.alipay")
public class AlipayProperties {

    public static final String MODE_MOCK = "MOCK";
    public static final String MODE_REAL = "REAL";
    public static final String SIGN_PUBLIC_KEY = "PUBLIC_KEY";
    public static final String SIGN_CERT = "CERT";

    /** MOCK（默认，用 moozu.pay.mock-channels-enabled 的模拟通道）/ REAL（加载 {@link AlipayChannelClient}） */
    private String mode = MODE_MOCK;

    /** 开放平台网关 */
    private String gatewayUrl = "https://openapi.alipay.com/gateway.do";

    /** 服务商第三方应用的 APPID */
    private String appId;

    /** 应用私钥（PKCS#8，Base64 或 PEM）；与 privateKeyPath 二选一 */
    private String privateKey;
    private String privateKeyPath;

    /** 验签方式：PUBLIC_KEY 公钥模式 / CERT 证书模式 */
    private String signMode = SIGN_PUBLIC_KEY;

    /** 公钥模式：支付宝公钥（Base64 或 PEM），或文件路径 */
    private String alipayPublicKey;
    private String alipayPublicKeyPath;

    /** 证书模式：应用公钥证书、支付宝公钥证书、支付宝根证书（文件路径） */
    private String appCertPath;
    private String alipayCertPath;
    private String alipayRootCertPath;

    /** 服务商 PID（extend_params.sys_service_provider_id，返佣用，可空） */
    private String sysServiceProviderId;

    /** 单次请求超时（毫秒） */
    private int timeoutMillis = 10_000;

    /** 被扫 WAIT_BUYER_PAY（顾客输密码）轮询间隔与次数；到时仍未付则撤销 */
    private long micropayPollIntervalMillis = 3_000;
    private int micropayPollTimes = 10;

    /** 主扫二维码有效期（timeout_express） */
    private String qrTimeoutExpress = "15m";

}
