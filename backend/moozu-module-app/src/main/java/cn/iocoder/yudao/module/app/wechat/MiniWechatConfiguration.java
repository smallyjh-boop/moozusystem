package cn.iocoder.yudao.module.app.wechat;

import cn.iocoder.yudao.module.app.framework.MiniAppProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 按配置选实现：moozu.app.wechat.mode = MOCK（默认）/ REAL；moozu.app.wechat.pay.mode = MOCK（默认）/ WXPAY_V3。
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

    @Bean
    public MiniPayGateway miniPayGateway(MiniAppProperties properties) {
        if ("WXPAY_V3".equalsIgnoreCase(properties.getWechat().getPay().getMode())) {
            return new WechatPayV3Gateway(properties.getWechat().getAppId(), properties.getWechat().getPay());
        }
        log.info("[小程序] 使用模拟支付（moozu.app.wechat.pay.mode=MOCK）");
        return new MockMiniPayGateway(properties.getWechat().getAppId());
    }

}
