package cn.iocoder.yudao.module.audit.framework;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** 防飞单与报表模块的部署配置（moozu.audit.*） */
@Data
@ConfigurationProperties(prefix = "moozu.audit")
public class AuditProperties {

    /**
     * 授权码摘要密钥（HMAC-SHA256）。库里只存摘要；生产必须由密钥管理服务注入，
     * 默认值仅供本地开发与测试。
     */
    private String codePepper = "dev-only-audit-code-pepper";

    /** 授权码位数（数字） */
    private int codeDigits = 8;

    /** 同一用户授权码连续错误次数上限（窗口内），超过锁定 */
    private int maxFailures = 5;

    /** 错误次数统计窗口（秒） */
    private int failureWindowSeconds = 600;

    /** 日终任务（账实核对 + 营业日报 + AI 日报）扫描间隔，<= 0 关闭定时任务（只能手工生成） */
    private long dayEndIntervalMs = 600_000;

    /** 日终任务向前补生成的天数（含上一个营业日） */
    private int dayEndCatchUpDays = 3;

    /**
     * AI 日报生成器：template（默认，规则模板）/ claude（Anthropic Messages API 写文字，校验不过、无密钥、
     * 失败、超时、超出每日上限时自动回退模板）。旧值 llm 视同 claude。
     */
    private String aiGenerator = "template";

    /** claude 生成器配置（moozu.audit.claude.*） */
    private Claude claude = new Claude();

    @Data
    public static class Claude {

        /** 模型 ID */
        private String model = "claude-opus-5-5";

        /** Messages API 地址前缀（测试指向本地假服务） */
        private String baseUrl = "https://api.anthropic.com";

        /** API 密钥所在的<b>环境变量名</b>（密钥只从环境变量读取，不进配置文件） */
        private String apiKeyEnv = "MOOZU_ANTHROPIC_API_KEY";

        /** anthropic-version 请求头 */
        private String apiVersion = "2026-10-21";

        /** 单次调用超时（秒，含读完响应），超时回退模板 */
        private int timeoutSeconds = 60;

        /** 单次输出上限（token） */
        private int maxTokens = 4000;

        /** 思考深度 output_config.effort（low / medium / high），日报用 low 即可 */
        private String effort = "low";

        /** 每门店每天（UTC 日）最多调用次数，超出直接用模板；<= 0 不限 */
        private int dailyCallLimitPerStore = 3;

        /** 拒答时由服务端换模型重试（server-side fallbacks "default"，beta 头 server-side-fallback-2026-07-01） */
        private boolean refusalFallback = true;

    }

}
