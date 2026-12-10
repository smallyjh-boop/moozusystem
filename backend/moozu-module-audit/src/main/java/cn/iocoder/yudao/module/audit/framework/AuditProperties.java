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

    /** AI 日报生成器：template（默认）/ llm（预留，未接入外部大模型时回退模板） */
    private String aiGenerator = "template";

}
