package cn.iocoder.yudao.module.device.framework;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.time.LocalTime;

/** 设备通道配置（moozu.device.*） */
@Component
@ConfigurationProperties(prefix = "moozu.device")
@Data
public class DeviceProperties {

    /** 下发通道：polling（HTTP 长轮询，默认，CI 无 NATS）/ nats（NATS 内置 MQTT 3.1.1） */
    private String channel = "polling";

    /**
     * 设备主密钥：设备密钥 = HMAC-SHA256(主密钥, "moozu-device|租户|门店|设备编号|密钥版本")，不入库。
     * 为空则拒绝一切设备请求（失败关闭）。生产由密钥管理服务注入；正式方案换成 mTLS 一机一证。
     */
    private String masterKey;

    /** 设备签名时间戳允许的偏差（毫秒） */
    private long signatureSkewMs = 300_000;

    /** 超过这么久没有心跳 / 请求即判定离线（毫秒） */
    private long offlineAfterMs = 30_000;

    /** 心跳写库的最小间隔（毫秒），降低写放大 */
    private long touchIntervalMs = 3_000;

    /** 长轮询最长等待（毫秒） */
    private long longPollMaxMs = 25_000;

    /** 长轮询内部检查间隔（毫秒；有下发时经本实例 / Redis 发布订阅立即唤醒，这里是兜底） */
    private long longPollCheckMs = 1_000;

    /**
     * 长轮询事件队列存放：redis（默认，多实例共享，设备连到任一实例都能取到）/ memory（进程内，仅单实例或测试）。
     * 没有 Redis 时自动退化为 memory。
     */
    private String pollingStore = "redis";

    /** Redis 事件队列的过期时间（毫秒；事件是 QoS 0，过期即丢，业务层重发） */
    private long eventTtlMs = 3_600_000;

    /** 对账：不一致且距上次下发超过这么久才重发（毫秒） */
    private long resendAfterMs = 5_000;

    /** 对账任务间隔（毫秒；0 = 不启动定时对账，只能手动触发） */
    private long reconcileIntervalMs = 5_000;

    /** 继电器期望状态全量修正（包房占用 vs 期望通电）的间隔（毫秒），兜底丢失的交易事件 */
    private long powerSweepIntervalMs = 300_000;

    /** 设备上报的变化时间可接受的范围：不早于云端时间减这么多（毫秒），超出用云端时间 */
    private long reportBackdateMaxMs = 86_400_000;

    /** 晚高峰禁止升级：开始（门店当地时间） */
    private LocalTime upgradeBlackoutStart = LocalTime.of(18, 0);

    /** 晚高峰禁止升级：结束（门店当地时间，可跨零点） */
    private LocalTime upgradeBlackoutEnd = LocalTime.of(4, 0);

    private Nats nats = new Nats();

    /** 包房级断网点单凭证有效期（分钟，G2）：网关断网、云端没有该房会话时顾客扫包房码签发 */
    private long guestRoomPassTtlMinutes = 240;

    /** 员工断网凭证有效期（分钟，H2）：后台 / 技师端登录期间定期续签，断网时凭它在网关员工页操作 */
    private long staffPassTtlMinutes = 720;

    /**
     * 包房服务出品单经门店网关打印（G3）：门店登记了网关时，云端出品单经设备通道下发 svc.ticket 给网关，
     * 由网关按档口打印并按点单幂等键去重（与网关离线本地打印共用一份"已打印"记录）。关掉则出品单只进档口待出品列表
     */
    private boolean svcTicketViaGateway = true;

    @Data
    public static class Nats {
        /** NATS 的 MQTT 端口，如 tcp://127.0.0.1:1883 */
        private String mqttUrl = "tcp://127.0.0.1:1883";
        /** 云端 MQTT 客户端编号（多节点部署时每个节点不同） */
        private String clientId = "moozu-cloud";
        private String username;
        private String password;
        /** 主题前缀：{prefix}/{租户}/{门店}/{设备编号}/{desired|event|reported|hb|uplink|status} */
        private String topicPrefix = "moozu";
    }

}
