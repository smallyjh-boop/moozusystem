package cn.iocoder.yudao.module.device.channel;

/**
 * MQTT 上行消息处理（由设备服务实现）。通道只负责解析主题，验签与业务处理在实现里做。
 */
public interface MqttUplinkHandler {

    /**
     * @param tenantId   主题里的租户
     * @param storeId    主题里的门店
     * @param deviceCode 主题里的设备编号
     * @param kind       reported（状态，保留消息）/ hb（心跳）/ uplink（业务事件）/ status（遗嘱 online/offline）
     * @param topic      完整主题（签名覆盖主题，防止把 A 设备的消息转发到 B 设备主题）
     * @param payload    消息体
     */
    void onMqttMessage(Long tenantId, Long storeId, String deviceCode, String kind, String topic, byte[] payload);

}
