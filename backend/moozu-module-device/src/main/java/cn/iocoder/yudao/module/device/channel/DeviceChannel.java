package cn.iocoder.yudao.module.device.channel;

import java.util.Map;

/**
 * 云端 → 设备的下发通道（架构方案第 7 节、realtime-poc 压测结论）：
 * <ul>
 *     <li>状态（通电、升级）：{@link #publishDesired} —— 期望状态 + 版本号，MQTT 用保留消息，设备随时上线都能拿到最新值；
 *     是否送达不靠通道保证，靠设备影子对账（上报不一致就重发）</li>
 *     <li>事件（点歌指令等）：{@link #sendEvent} —— QoS 0，不保证送达；业务层用"带同一消息 ID 重发 + 设备按 ID 幂等 +
 *     设备回报即确认"保证最终一致</li>
 * </ul>
 * 实现：{@link PollingDeviceChannel}（HTTP 长轮询，默认，始终可用作降级）、{@link NatsDeviceChannel}（NATS 内置 MQTT 3.1.1）。
 */
public interface DeviceChannel {

    /** 通道名（polling / nats） */
    String name();

    /**
     * 下发期望状态。desired 已按门店规则过滤（如晚高峰去掉升级键），version 为影子期望版本。
     * 实现不得抛异常影响业务（失败由对账重发兜底）。
     */
    void publishDesired(DeviceTarget target, long version, Map<String, Object> desired);

    /** 下发事件（QoS 0，可能丢，业务层负责重发与幂等） */
    void sendEvent(DeviceTarget target, DeviceEventMessage event);

    /** 设备被吊销：清掉通道里与它相关的缓存 / 保留消息 */
    void onRevoked(DeviceTarget target);

    /** 下发目标 */
    record DeviceTarget(Long tenantId, Long storeId, Long deviceId, String deviceCode, Long parentDeviceId) {
    }

    /**
     * 下发事件
     *
     * @param msgId   消息 ID（重发时不变，设备按它幂等）
     * @param type    事件类型，如 karaoke.command、printer.print
     * @param payload 事件内容（JSON 对象）
     * @param ts      云端时间（毫秒）
     */
    record DeviceEventMessage(String msgId, String type, Object payload, long ts) {
    }

}
