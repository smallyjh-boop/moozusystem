package cn.iocoder.yudao.module.pay.channel.mock;

import cn.iocoder.yudao.module.pay.channel.MoozuGrouponClient;
import cn.iocoder.yudao.module.pay.channel.MoozuPayChannelClient;
import cn.iocoder.yudao.module.pay.framework.MoozuPayMethods;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 模拟通道（moozu.pay.mock-channels-enabled=true 时加载）：微信、支付宝、美团、抖音各一个，共用一个内存模拟平台。
 * 真实通道接入后，按通道编码换成真实实现（同一接口），本配置在生产保持关闭。
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "moozu.pay", name = "mock-channels-enabled", havingValue = "true")
public class MockChannelConfiguration {

    @Bean
    public MockPayPlatform moozuMockPayPlatform() {
        return new MockPayPlatform();
    }

    @Bean
    public MoozuPayChannelClient moozuMockWechatPayClient(MockPayPlatform moozuMockPayPlatform) {
        return new MockPayChannelClient(MoozuPayMethods.WECHAT, moozuMockPayPlatform);
    }

    @Bean
    public MoozuPayChannelClient moozuMockAlipayClient(MockPayPlatform moozuMockPayPlatform) {
        return new MockPayChannelClient(MoozuPayMethods.ALIPAY, moozuMockPayPlatform);
    }

    @Bean
    public MoozuGrouponClient moozuMockMeituanClient(MockPayPlatform moozuMockPayPlatform) {
        return new MockGrouponClient(MoozuPayMethods.MEITUAN, moozuMockPayPlatform);
    }

    @Bean
    public MoozuGrouponClient moozuMockDouyinClient(MockPayPlatform moozuMockPayPlatform) {
        return new MockGrouponClient(MoozuPayMethods.DOUYIN, moozuMockPayPlatform);
    }

}
