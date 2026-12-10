package cn.iocoder.yudao.module.device.service;

/**
 * 设备上行业务事件（Spring 应用事件，同步发布，已验签、已去重）：如打印完成、播放盒按键等。
 * 订阅方用 {@code @EventListener}，调用时已处于设备所属的租户、门店上下文。
 *
 * @param msgId   设备生成的消息 ID（重发不变，云端按它去重）
 * @param type    事件类型
 * @param payload 事件内容（JSON 对象）
 */
public record DeviceUplinkEvent(Long tenantId, Long storeId, Long deviceId, String deviceCode, String deviceType,
                                String msgId, String type, Object payload) {
}
