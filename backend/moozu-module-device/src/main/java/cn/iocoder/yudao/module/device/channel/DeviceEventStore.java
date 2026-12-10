package cn.iocoder.yudao.module.device.channel;

import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * 长轮询通道的待取事件存储（按设备、有界、同一消息 ID 只保留最新一份）。
 * 实现：{@link InMemoryDeviceEventStore}（单实例 / 测试）、{@link RedisDeviceEventStore}（多实例共享，默认）。
 */
public interface DeviceEventStore {

    /** 入队；返回因超出上限被丢弃的最旧事件数 */
    int offer(Long deviceId, DeviceChannel.DeviceEventMessage event, int maxQueued);

    /** 原子取走这些设备的事件（按设备分组，组内先进先出；只有一个轮询者能取到同一事件） */
    Map<Long, List<DeviceChannel.DeviceEventMessage>> drain(Collection<Long> deviceIds);

    /** 清掉该设备的全部事件（吊销） */
    void clear(Long deviceId);

}
