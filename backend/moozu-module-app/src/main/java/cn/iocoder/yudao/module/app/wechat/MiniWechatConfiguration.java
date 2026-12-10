package cn.iocoder.yudao.module.app.wechat;

import cn.iocoder.yudao.module.app.framework.MiniAppProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 按配置选实现：moozu.app.wechat.mode = MOCK（默认）/ REAL。支付不在这里：小程序付款走收银模块的支付通道（MoozuPay，Q3）。
 * 真实实现缺少必填配置时启动失败（失败关闭），不会悄悄退回模拟。
 */
@Configuration(proxyBeanMethods = false)
@Slf4j
public class MiniWechatConfiguration {

    @Bean
    public WxMiniClient miniWxClient(MiniAppProperties properties) {
        if ("REAL".equalsIgnoreCase(properties.getWechat().getMode())) {
            return new HttpWxMiniClient(properties);
        }
        log.info("[小程序] 使用模拟微信接口（moozu.app.wechat.mode=MOCK）");
        return new MockWxMiniClient(properties);
    }


}
