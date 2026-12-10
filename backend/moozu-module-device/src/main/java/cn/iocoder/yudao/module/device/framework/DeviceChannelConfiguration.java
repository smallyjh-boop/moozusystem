package cn.iocoder.yudao.module.device.framework;

import cn.iocoder.yudao.module.device.channel.DeviceChannel;
import cn.iocoder.yudao.module.device.channel.NatsDeviceChannel;
import cn.iocoder.yudao.module.device.channel.PollingDeviceChannel;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

/**
 * 下发通道选择：moozu.device.channel = polling（默认）/ nats。HTTP 长轮询通道始终存在（降级、无 MQTT 的设备）。
 * 业务代码注入 {@link DeviceChannel} 即可（nats 模式下 @Primary 的 NATS 通道优先）。
 */
@Configuration(proxyBeanMethods = false)
public class DeviceChannelConfiguration {

    @Bean
    public PollingDeviceChannel pollingDeviceChannel() {
        return new PollingDeviceChannel();
    }

    @Bean(initMethod = "start", destroyMethod = "close")
    @Primary
    @ConditionalOnProperty(prefix = "moozu.device", name = "channel", havingValue = "nats")
    public NatsDeviceChannel natsDeviceChannel(DeviceProperties properties, PollingDeviceChannel polling) {
        return new NatsDeviceChannel(properties.getNats(), polling);
    }

}
