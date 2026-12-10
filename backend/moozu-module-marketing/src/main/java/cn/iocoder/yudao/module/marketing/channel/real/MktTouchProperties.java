package cn.iocoder.yudao.module.marketing.channel.real;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 真实触达通道配置（moozu.marketing.touch.*）。默认全部 MOCK（只用模拟通道）；拿到账号后把对应 mode 改成 REAL。
 * 密钥（SecretKey / AccessKeySecret / 企业微信 secret / 机器人 key）只能经环境变量 / 密钥管理注入，
 * 在 application.yaml 里写成 ${MOOZU_TENCENT_SMS_SECRET_KEY:} 这类占位，绝不写进仓库；发送日志里不出现密钥与完整手机号。
 */
@Data
@ConfigurationProperties(prefix = "moozu.marketing.touch")
public class MktTouchProperties {

    public static final String MODE_REAL = "REAL";

    private Sms sms = new Sms();
    private Wecom wecom = new Wecom();

    @Data
    public static class Sms {
        /** MOCK / REAL */
        private String mode = "MOCK";
        /** REAL 时用哪家：TENCENT（腾讯云短信 API 3.0）/ ALIYUN（阿里云短信 dysmsapi 2017-05-25） */
        private String provider = "TENCENT";
        private int timeoutMillis = 5_000;
        private Tencent tencent = new Tencent();
        private Aliyun aliyun = new Aliyun();
    }

    /** 模板参数方式：CONTENT = 模板只有一个变量，放整段营销文案；NONE = 固定文案模板，不传参数 */
    public static final String PARAM_CONTENT = "CONTENT";
    public static final String PARAM_NONE = "NONE";

    @Data
    public static class Tencent {
        private String endpoint = "https://sms.tencentcloudapi.com";
        private String region = "ap-guangzhou";
        private String secretId;
        private String secretKey;
        /** 短信应用 SdkAppId（1400 开头） */
        private String sdkAppId;
        /** 已审核的短信签名内容 */
        private String signName;
        /** 已审核的模板 ID */
        private String templateId;
        private String templateParamMode = PARAM_CONTENT;
    }

    @Data
    public static class Aliyun {
        private String endpoint = "https://dysmsapi.aliyuncs.com";
        private String regionId = "cn-hangzhou";
        private String accessKeyId;
        private String accessKeySecret;
        private String signName;
        /** 模板 CODE（SMS_ 开头） */
        private String templateCode;
        private String templateParamMode = PARAM_CONTENT;
        /** CONTENT 模式下模板里的变量名（如模板 "${content}，拒收请回复R" 填 content） */
        private String templateParamName = "content";
    }

    @Data
    public static class Wecom {
        /** MOCK / REAL */
        private String mode = "MOCK";
        private String apiBase = "https://qyapi.weixin.qq.com";
        private int timeoutMillis = 5_000;
        /** 应用消息（发给企业成员）：企业 ID、应用 AgentId、应用 Secret；三项都填才启用 */
        private String corpId;
        private Long agentId;
        private String secret;
        /** 群机器人 webhook 的 key（地址 …/cgi-bin/webhook/send?key= 后面那段）；填了才启用 */
        private String robotWebhookKey;
    }

}
