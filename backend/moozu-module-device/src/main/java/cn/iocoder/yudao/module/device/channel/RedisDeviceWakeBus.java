package cn.iocoder.yudao.module.device.channel;

import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * 跨实例唤醒长轮询（Redis 发布订阅，频道 {@code moozu:device:wake}，消息"节点 ID|设备 ID"）：
 * 某实例下发期望状态 / 事件时，挂在其他实例上的该设备长轮询立即返回，不必等 long-poll-check-ms。
 * 发布订阅丢了也不影响正确性：长轮询按 long-poll-check-ms 定时查库 / 查 Redis 事件兜底。
 */
@Slf4j
public class RedisDeviceWakeBus implements AutoCloseable {

    static final String CHANNEL = "moozu:device:wake";

    private final StringRedisTemplate redis;
    private final PollingDeviceChannel channel;
    private final String nodeId = UUID.randomUUID().toString();
    private final RedisMessageListenerContainer container = new RedisMessageListenerContainer();

    public RedisDeviceWakeBus(StringRedisTemplate redis, PollingDeviceChannel channel) {
        this.redis = redis;
        this.channel = channel;
    }

    public void start() {
        if (redis == null) {
            log.warn("[device] 没有 Redis：长轮询只能唤醒本实例（其他实例靠定时检查）");
            return;
        }
        container.setConnectionFactory(redis.getRequiredConnectionFactory());
        container.addMessageListener((message, pattern) -> {
            String body = new String(message.getBody(), StandardCharsets.UTF_8);
            int i = body.indexOf('|');
            if (i <= 0 || body.substring(0, i).equals(nodeId)) {
                return; // 自己发的：本地已唤醒
            }
            try {
                channel.wakeLocal(Long.valueOf(body.substring(i + 1)));
            } catch (NumberFormatException ignored) {
                // 非法消息忽略
            }
        }, new ChannelTopic(CHANNEL));
        container.afterPropertiesSet();
        container.start();
        channel.setRemoteWake(this::publish);
        log.info("[device] 长轮询跨实例唤醒已启用（Redis 频道 {}）", CHANNEL);
    }

    void publish(Long deviceId) {
        try {
            redis.convertAndSend(CHANNEL, nodeId + "|" + deviceId);
        } catch (RuntimeException e) {
            log.debug("[device] 跨实例唤醒发布失败（由定时检查兜底）：{}", e.getMessage());
        }
    }

    @Override
    public void close() throws Exception {
        channel.setRemoteWake(null);
        if (redis != null) {
            container.stop();
            container.destroy();
        }
    }

}
