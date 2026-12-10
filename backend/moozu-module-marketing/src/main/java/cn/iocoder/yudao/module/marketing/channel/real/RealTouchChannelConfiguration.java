package cn.iocoder.yudao.module.marketing.channel.real;

import cn.iocoder.yudao.module.marketing.channel.TouchChannel;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 真实触达通道：按配置加载（默认都不加载，只有模拟通道）。真实通道 getOrder 高于模拟通道，
 * MktTouchService 按顺序取第一个支持该通道编码的实现 → 配了真实通道就走真实通道；频控 / 退订在 MktTouchService，不受影响。
 * 缺必填配置时启动失败（报错只说缺哪个配置项，不带密钥）。
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(MktTouchProperties.class)
public class RealTouchChannelConfiguration {

    @Bean
    @ConditionalOnProperty(prefix = "moozu.marketing.touch.sms", name = "mode", havingValue = MktTouchProperties.MODE_REAL)
    public TouchChannel moozuRealSmsTouchChannel(MktTouchProperties moozuMktTouchProperties) {
        MktTouchProperties.Sms sms = moozuMktTouchProperties.getSms();
        return switch (sms.getProvider()) {
            case "TENCENT" -> new TencentSmsTouchChannel(sms);
            case "ALIYUN" -> new AliyunSmsTouchChannel(sms);
            default -> throw new IllegalStateException("moozu.marketing.touch.sms.provider 只能是 TENCENT 或 ALIYUN");
        };
    }

    @Bean
    @ConditionalOnProperty(prefix = "moozu.marketing.touch.wecom", name = "mode", havingValue = MktTouchProperties.MODE_REAL)
    public TouchChannel moozuWecomTouchChannel(MktTouchProperties moozuMktTouchProperties) {
        return new WecomTouchChannel(moozuMktTouchProperties.getWecom());
    }

}
