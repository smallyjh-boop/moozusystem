package cn.iocoder.yudao.module.pay.framework;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** 收银模块配置（moozu.pay.*） */
@Data
@ConfigurationProperties(prefix = "moozu.pay")
public class MoozuPayProperties {

    /** 商户敏感字段加密密钥（Base64 的 32 字节 AES-256 密钥）；生产由密钥管理注入，为空则不能保存 / 使用商户密钥 */
    private String secretKey;

    /** 回调地址前缀（下单时拼成 {notifyBaseUrl}/admin-api/pay/notify/{通道}/{租户}/{门店} 交给通道） */
    private String notifyBaseUrl = "http://127.0.0.1:48080";

    /** 是否加载模拟支付 / 团购通道（真实通道接入前唯一实现；生产在真实通道就绪前保持关闭即无法收款） */
    private boolean mockChannelsEnabled = false;

    /** 分账比例上限（万分比，微信服务商默认最多 30%） */
    private int profitShareMaxBps = 3000;

    /** 被扫"支付中"（顾客输密码）后，多少秒内未结果需要收银端轮询查询；仅提示用 */
    private int micropayPollSeconds = 30;

    /** 真实微信支付 v3 服务商通道（默认不启用；启用后子商户配置的密钥为 {"mode":"REAL"} 的才走真实通道，其余仍走模拟） */
    private Wechat wechat = new Wechat();

    /**
     * 微信支付服务商身份（全局，服务商 = 本平台）。私钥、APIv3 密钥只从环境变量 / 密钥文件注入，不写进配置文件和代码；
     * 子商户配置的加密密钥 JSON 可逐项覆盖（品牌自己是服务商时）。
     */
    @Data
    public static class Wechat {
        /** 是否加载真实通道（false 时 WECHAT 只有模拟实现） */
        private boolean enabled = false;
        /** 接口域名（测试时指向本地假服务） */
        private String baseUrl = "https://api.mch.weixin.qq.com";
        /** 服务商商户号 sp_mchid */
        private String spMchId;
        /** 服务商 AppID sp_appid（服务商公众号 / 小程序） */
        private String spAppId;
        /** 商户 API 证书序列号 */
        private String merchantSerialNo;
        /** 商户 API 私钥文件（PKCS#8 PEM，apiclient_key.pem）路径 */
        private String privateKeyPath;
        /** 商户 API 私钥 PEM 内容（只从环境变量 MOOZU_PAY_WECHAT_PRIVATEKEY 注入；与 privateKeyPath 二选一） */
        private String privateKey;
        /** APIv3 密钥（32 字节，只从环境变量 MOOZU_PAY_WECHAT_APIV3KEY 注入） */
        private String apiV3Key;
        /** 应答 / 回调验签方式：PUBLIC_KEY 微信支付公钥（新商户默认）/ PLATFORM_CERT 平台证书（自动下载、按序列号缓存） */
        private String verifyMode = "PUBLIC_KEY";
        /** 微信支付公钥 ID（PUB_KEY_ID_ 开头，即 Wechatpay-Serial） */
        private String publicKeyId;
        /** 微信支付公钥文件（pub_key.pem）路径 */
        private String publicKeyPath;
        /** 退款结果通知地址前缀（空则用 moozu.pay.notify-base-url）；拼成 …/admin-api/pay/notify/{通道}/{租户}/{门店}/refund */
        private String refundNotifyBaseUrl;
        /** 连接 / 读超时（毫秒） */
        private int connectTimeoutMs = 5000;
        private int readTimeoutMs = 10000;
        /** 查询类接口（GET）网络错误 / 5xx 的重试次数 */
        private int queryRetries = 2;
        /** 付款码 USERPAYING 后轮询间隔（毫秒）与总等待（秒），超时撤销 */
        private int micropayPollIntervalMs = 5000;
        private int micropayTimeoutSeconds = 30;
        /** 分账回退的回退方商户号（空 = 服务商商户号） */
        private String profitShareReturnMchId;
    }

}
