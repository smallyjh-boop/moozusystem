package cn.iocoder.yudao.module.pay.framework;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** 收银模块配置（moozu.pay.*） */
@Data
@ConfigurationProperties(prefix = "moozu.pay")
public class MoozuPayProperties {

    /** 商户敏感字段加密密钥（Base64 的 32 字节 AES-256 密钥）；生产由密钥管理注入，为空则不能保存 / 使用商户密钥 */
    private String secretKey;

    /** 回调地址前缀（下单时拼成 {notifyBaseUrl}/admin-api/pay/notify/{通道}/{租户}/{门店} 交给通道） */
    private String notifyBaseUrl = "http://127.0.0.1:48080";

    /** 是否加载模拟支付 / 团购通道（真实通道接入前唯一实现；生产在真实通道就绪前保持关闭即无法收款） */
    private boolean mockChannelsEnabled = false;

    /** 分账比例上限（万分比，微信服务商默认最多 30%） */
    private int profitShareMaxBps = 3000;

    /** 被扫"支付中"（顾客输密码）后，多少秒内未结果需要收银端轮询查询；仅提示用 */
    private int micropayPollSeconds = 30;

}
