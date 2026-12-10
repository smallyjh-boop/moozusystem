package cn.iocoder.yudao.module.app.framework;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 顾客侧 / 微信小程序配置（moozu.app.*）。
 * <p>
 * 敏感值（AppSecret、商户 APIv3 密钥、商户私钥）只从环境变量或密钥管理读取，配置文件里写 ${环境变量}，不得写明文。
 * 本地开发默认全部走模拟实现（mode = MOCK）。
 */
@Component
@ConfigurationProperties(prefix = "moozu.app")
@Data
public class MiniAppProperties {

    /** 顾客登录令牌有效期（小时） */
    private int memberTokenTtlHours = 24 * 7;
    /** 顾客会话令牌最长有效期（小时）；会话结束会更早失效 */
    private int roomTokenTtlHours = 12;
    /** 包房码默认有效期（天） */
    private int roomSceneTtlDays = 365;
    /** H5 顾客端入口（生成 H5 二维码链接用），如 https://m.example.com/#/pages/index/index */
    private String h5EntryUrl = "";

    private Wechat wechat = new Wechat();

    @Data
    public static class Wechat {
        /** MOCK 模拟（默认，本地开发 / 测试）/ REAL 调微信官方接口 */
        private String mode = "MOCK";
        /** 小程序 AppID（公开信息，可写配置） */
        private String appId = "wx-mock-appid";
        /** 小程序 AppSecret：只能来自环境变量 MOOZU_WX_APP_SECRET 或密钥管理 */
        private String appSecret = "";
        /** 小程序码打开的页面（扫码后进入，参数在 scene） */
        private String entryPage = "pages/index/index";
        /** 小程序版本：release 正式版 / trial 体验版 / develop 开发版（生成小程序码、订阅消息跳转用） */
        private String envVersion = "release";
        /** 订阅消息模板：用途 → 模板编号（在小程序后台"订阅消息"里选用后填） */
        private Map<String, String> templates = new LinkedHashMap<>(Map.of(
                "CLOCK_EXTENSION_PENDING", "mock-tpl-clock-ext",
                "BILL_DUE", "mock-tpl-bill-due",
                "RESERVATION_REMIND", "mock-tpl-reservation"));
        private Pay pay = new Pay();
    }

    @Data
    public static class Pay {
        /** MOCK 模拟（默认）/ WXPAY_V3 微信支付 v3 JSAPI */
        private String mode = "MOCK";
        /** 商户号 */
        private String mchId = "";
        /** 商户 API 证书序列号 */
        private String mchSerialNo = "";
        /** 商户 API 私钥 PEM 文件路径（文件由密钥管理挂载，不进仓库） */
        private String privateKeyPath = "";
        /** APIv3 密钥：只能来自环境变量 MOOZU_WXPAY_API_V3_KEY 或密钥管理 */
        private String apiV3Key = "";
        /** 微信支付公钥 ID 与公钥 PEM 文件路径（验回调签名，"微信支付公钥"模式） */
        private String platformPublicKeyId = "";
        private String platformPublicKeyPath = "";
        /** 支付结果回调地址前缀（公网 https），实际地址 = 前缀 + /app-api/wx-pay/notify/{租户编号} */
        private String notifyBaseUrl = "";
    }

}
