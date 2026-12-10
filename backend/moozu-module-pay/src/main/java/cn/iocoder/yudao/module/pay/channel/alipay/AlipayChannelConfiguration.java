package cn.iocoder.yudao.module.pay.channel.alipay;

import cn.iocoder.yudao.module.pay.channel.MoozuPayChannelClient;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 支付宝真实通道：moozu.pay.alipay.mode=REAL 时加载（默认 MOCK 不加载）。启动时就加载密钥 / 证书，缺配置直接启动失败
 * （报错只说缺哪个配置项，不带密钥内容）。与模拟通道同时存在时真实通道优先（{@link AlipayChannelClient#getOrder()}）。
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(AlipayProperties.class)
public class AlipayChannelConfiguration {

    @Bean
    @ConditionalOnProperty(prefix = "moozu.pay.alipay", name = "mode", havingValue = AlipayProperties.MODE_REAL)
    public MoozuPayChannelClient moozuAlipayChannelClient(AlipayProperties moozuAlipayProperties) {
        return new AlipayChannelClient(moozuAlipayProperties);
    }

}
