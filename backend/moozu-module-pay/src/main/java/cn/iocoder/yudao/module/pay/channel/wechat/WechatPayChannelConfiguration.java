package cn.iocoder.yudao.module.pay.channel.wechat;

import cn.iocoder.yudao.module.pay.channel.MoozuPayChannelClient;
import cn.iocoder.yudao.module.pay.framework.MoozuPayProperties;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import cn.hutool.crypto.digest.DigestUtil;

import java.time.Clock;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 真实微信支付 v3 服务商通道（moozu.pay.wechat.enabled=true 时加载，默认不加载）。加载后仍按子商户配置选择：
 * 密钥 JSON mode=REAL 走真实通道，其余走模拟通道。服务商身份每次调用时按配置解析（缺项报错、不含密钥值）。
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "moozu.pay.wechat", name = "enabled", havingValue = "true")
public class WechatPayChannelConfiguration {

    @Bean
    public MoozuPayChannelClient moozuWechatPayModeRouter(MoozuPayProperties moozuPayProperties,
                                                          ObjectProvider<MoozuPayChannelClient> moozuPayChannelClients) {
        // 解析结果按（子商户密钥摘要）缓存，避免每次调用读文件、解析密钥；改配置后密钥变了自然换一份
        Map<String, WechatPayV3Config> cache = new ConcurrentHashMap<>();
        WechatPayV3ChannelClient real = new WechatPayV3ChannelClient(m -> cache.computeIfAbsent(
                DigestUtil.sha256Hex(String.valueOf(m.secret())),
                k -> WechatPayV3Config.resolve(moozuPayProperties.getWechat(), m)), Clock.systemUTC(), Thread::sleep);
        return new WechatPayModeRouter(real, moozuPayChannelClients);
    }

}
