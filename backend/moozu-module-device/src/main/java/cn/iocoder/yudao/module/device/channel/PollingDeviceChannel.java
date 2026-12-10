package cn.iocoder.yudao.module.device.channel;

import lombok.extern.slf4j.Slf4j;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * HTTP 长轮询通道（默认；没有 MQTT 的环境、测试、以及 NATS 模式下的降级通道）。
 *
 * <ul>
 *     <li>期望状态不在这里缓存：设备每次轮询都从影子表取"版本比设备已知的新"或"需要对账重发"的期望状态，
 *     这里只负责唤醒正在等待的长轮询</li>
 *     <li>事件放进按设备的内存队列（有界，满了丢最旧的），轮询时取走 —— 语义等同 QoS 0：
 *     进程重启或多节点时可能丢，由业务层带同一消息 ID 重发</li>
 *     <li>挂在网关下的设备（继电器、打印机）：唤醒和事件都同时通知上级网关，由网关代取</li>
 * </ul>
 * 多节点部署：唤醒只在本节点生效，其他节点上的长轮询靠定时检查（{@code moozu.device.long-poll-check-ms}）发现；
 * 事件队列需改为 Redis 列表或直接切 NATS。
 */
@Slf4j
public class PollingDeviceChannel implements DeviceChannel {

    static final int MAX_QUEUED_EVENTS = 200;

    private final Map<Long, Signal> signals = new ConcurrentHashMap<>();
    private final Map<Long, Deque<DeviceEventMessage>> events = new ConcurrentHashMap<>();

    @Override
    public String name() {
        return "polling";
    }

    @Override
    public void publishDesired(DeviceTarget target, long version, Map<String, Object> desired) {
        wake(target.deviceId());
        wake(target.parentDeviceId());
    }

    @Override
    public void sendEvent(DeviceTarget target, DeviceEventMessage event) {
        Deque<DeviceEventMessage> q = events.computeIfAbsent(target.deviceId(), k -> new ArrayDeque<>());
        synchronized (q) {
            q.removeIf(e -> e.msgId().equals(event.msgId())); // 同一消息 ID 重发：只保留最新一份
            q.addLast(event);
            while (q.size() > MAX_QUEUED_EVENTS) {
                DeviceEventMessage dropped = q.removeFirst();
                log.warn("[device] 设备 {} 事件队列已满，丢弃最旧事件 {}", target.deviceCode(), dropped.msgId());
            }
        }
        wake(target.deviceId());
        wake(target.parentDeviceId());
    }

    @Override
    public void onRevoked(DeviceTarget target) {
        events.remove(target.deviceId());
        wake(target.deviceId());
    }

    /** 取走这些设备排队的事件（按设备分组） */
    public Map<Long, List<DeviceEventMessage>> drainEvents(Collection<Long> deviceIds) {
        Map<Long, List<DeviceEventMessage>> out = new java.util.LinkedHashMap<>();
        for (Long id : deviceIds) {
            Deque<DeviceEventMessage> q = events.get(id);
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

    /** 当前唤醒代数（先读代数、再查库、最后 await，避免丢唤醒） */
    public long generation(Long deviceId) {
        return signal(deviceId).generation();
    }

    /** 等待唤醒或超时；返回是否被唤醒 */
    public boolean await(Long deviceId, long seenGeneration, long timeoutMs) {
        return signal(deviceId).await(seenGeneration, timeoutMs);
    }

    void wake(Long deviceId) {
        if (deviceId != null) {
            signal(deviceId).bump();
        }
    }

    private Signal signal(Long deviceId) {
        return signals.computeIfAbsent(deviceId, k -> new Signal());
    }

    static final class Signal {
        private long generation;

        synchronized long generation() {
            return generation;
        }

        synchronized void bump() {
            generation++;
            notifyAll();
        }

        synchronized boolean await(long seen, long timeoutMs) {
            long deadline = System.currentTimeMillis() + timeoutMs;
            while (generation == seen) {
                long left = deadline - System.currentTimeMillis();
                if (left <= 0) {
                    return false;
                }
                try {
                    wait(left);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
            return true;
        }
    }

}
