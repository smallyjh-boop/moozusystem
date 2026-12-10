package cn.iocoder.yudao.module.pay.framework;

import cn.iocoder.yudao.module.trade.service.bill.PaymentMethodProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Set;

/** 收银模块配置：登记收款方式（交易模块扩展点） */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(MoozuPayProperties.class)
public class MoozuPayConfiguration {

    @Bean
    public PaymentMethodProvider moozuPayMethodProvider() {
        return () -> Set.of(MoozuPayMethods.WECHAT, MoozuPayMethods.ALIPAY,
                MoozuPayMethods.GROUPON_MT, MoozuPayMethods.GROUPON_DY);
    }

}
