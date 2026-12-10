package cn.iocoder.yudao.module.pay.service;

import cn.iocoder.yudao.module.pay.channel.MoozuGrouponClient;
import cn.iocoder.yudao.module.pay.channel.MoozuPayChannelClient;
import jakarta.annotation.Resource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.pay.enums.MoozuPayErrorCodes.GROUPON_PLATFORM_INVALID;
import static cn.iocoder.yudao.module.pay.enums.MoozuPayErrorCodes.MERCHANT_CHANNEL_INVALID;

/** 按编码找支付通道 / 团购平台实现（真实实现接入后与模拟实现同一接口，按配置只加载一个） */
@Component
public class MoozuPayChannelRegistry {

    @Resource
    private ObjectProvider<MoozuPayChannelClient> moozuPayChannelClients;
    @Resource
    private ObjectProvider<MoozuGrouponClient> moozuGrouponClients;

    public MoozuPayChannelClient payClient(String channel) {
        return moozuPayChannelClients.orderedStream().filter(c -> c.channel().equals(channel)).findFirst()
                .orElseThrow(() -> exception(MERCHANT_CHANNEL_INVALID, channel + "（未接入）"));
    }

    public MoozuGrouponClient grouponClient(String platform) {
        return moozuGrouponClients.orderedStream().filter(c -> c.platform().equals(platform)).findFirst()
                .orElseThrow(() -> exception(GROUPON_PLATFORM_INVALID, platform + "（未接入）"));
    }

}
