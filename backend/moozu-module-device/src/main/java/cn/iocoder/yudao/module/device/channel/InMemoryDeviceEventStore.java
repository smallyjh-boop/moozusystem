package cn.iocoder.yudao.module.device.channel;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** 进程内事件队列（单实例部署 / 单元测试；多实例时设备连到别的实例会取不到） */
public class InMemoryDeviceEventStore implements DeviceEventStore {

    private final Map<Long, Deque<DeviceChannel.DeviceEventMessage>> events = new ConcurrentHashMap<>();

    @Override
    public int offer(Long deviceId, DeviceChannel.DeviceEventMessage event, int maxQueued) {
        Deque<DeviceChannel.DeviceEventMessage> q = events.computeIfAbsent(deviceId, k -> new ArrayDeque<>());
        int dropped = 0;
        synchronized (q) {
            q.removeIf(e -> e.msgId().equals(event.msgId())); // 同一消息 ID 重发：只保留最新一份
            q.addLast(event);
            while (q.size() > maxQueued) {
                q.removeFirst();
                dropped++;
            }
        }
        return dropped;
    }

    @Override
    public Map<Long, List<DeviceChannel.DeviceEventMessage>> drain(Collection<Long> deviceIds) {
        Map<Long, List<DeviceChannel.DeviceEventMessage>> out = new LinkedHashMap<>();
        for (Long id : deviceIds) {
            Deque<DeviceChannel.DeviceEventMessage> q = events.get(id);
            if (q == null) {
                continue;
            }
            synchronized (q) {
                if (!q.isEmpty()) {
                    out.put(id, new ArrayList<>(q));
                    q.clear();
                }
            }
        }
        return out;
    }

    @Override
    public void clear(Long deviceId) {
        events.remove(deviceId);
    }

}
