package cn.iocoder.yudao.module.device.framework;

import cn.iocoder.yudao.module.device.channel.DeviceChannel;
import cn.iocoder.yudao.module.device.channel.NatsDeviceChannel;
import cn.iocoder.yudao.module.device.channel.PollingDeviceChannel;
import cn.iocoder.yudao.module.device.channel.RedisDeviceEventStore;
import cn.iocoder.yudao.module.device.channel.RedisDeviceWakeBus;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * 下发通道选择：moozu.device.channel = polling（默认）/ nats。HTTP 长轮询通道始终存在（降级、无 MQTT 的设备）。
 * 业务代码注入 {@link DeviceChannel} 即可（nats 模式下 @Primary 的 NATS 通道优先）。
 * 多实例：长轮询的事件队列放 Redis（moozu.device.polling-store=redis，默认），跨实例唤醒走 Redis 发布订阅。
 */
@Slf4j
@Configuration(proxyBeanMethods = false)
public class DeviceChannelConfiguration {

    @Bean
    public PollingDeviceChannel pollingDeviceChannel(DeviceProperties properties,
                                                     ObjectProvider<StringRedisTemplate> redisProvider) {
        StringRedisTemplate redis = redisProvider.getIfAvailable();
        if ("redis".equalsIgnoreCase(properties.getPollingStore()) && redis != null) {
            return new PollingDeviceChannel(new RedisDeviceEventStore(redis, properties.getEventTtlMs()));
        }
        log.warn("[device] 长轮询事件队列使用进程内存储（仅适合单实例部署）");
        return new PollingDeviceChannel();
    }

    /** 跨实例唤醒（事件队列在 Redis 时启用；没有 Redis 时 start 为空操作） */
    @Bean(initMethod = "start", destroyMethod = "close")
    @ConditionalOnProperty(prefix = "moozu.device", name = "polling-store", havingValue = "redis", matchIfMissing = true)
    public RedisDeviceWakeBus deviceWakeBus(PollingDeviceChannel pollingDeviceChannel,
                                            ObjectProvider<StringRedisTemplate> redisProvider) {
        return new RedisDeviceWakeBus(redisProvider.getIfAvailable(), pollingDeviceChannel);
    }

    @Bean(initMethod = "start", destroyMethod = "close")
    @Primary
    @ConditionalOnProperty(prefix = "moozu.device", name = "channel", havingValue = "nats")
    public NatsDeviceChannel natsDeviceChannel(DeviceProperties properties, PollingDeviceChannel polling) {
        return new NatsDeviceChannel(properties.getNats(), polling);
    }

}
