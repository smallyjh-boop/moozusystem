package cn.iocoder.yudao.module.device.channel;

import lombok.extern.slf4j.Slf4j;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * HTTP 长轮询通道（默认；没有 MQTT 的环境、测试、以及 NATS 模式下的降级通道）。
 *
 * <ul>
 *     <li>期望状态不在这里缓存：设备每次轮询都从影子表取"版本比设备已知的新"或"需要对账重发"的期望状态，
 *     这里只负责唤醒正在等待的长轮询</li>
 *     <li>事件放进按设备的有界队列（{@link DeviceEventStore}，满了丢最旧的），轮询时原子取走 —— 语义等同 QoS 0，
 *     由业务层带同一消息 ID 重发。多实例部署用 {@link RedisDeviceEventStore}（默认，moozu.device.polling-store=redis），
 *     设备连到任一实例都能取到；单元测试 / 单实例可用进程内队列</li>
 *     <li>唤醒：本实例立即唤醒；配了 {@link RedisDeviceWakeBus} 时经 Redis 发布订阅唤醒其他实例上的长轮询，
 *     发布订阅丢失由 {@code moozu.device.long-poll-check-ms} 定时检查兜底</li>
 *     <li>挂在网关下的设备（继电器、打印机）：唤醒和事件都同时通知上级网关，由网关代取</li>
 * </ul>
 */
@Slf4j
public class PollingDeviceChannel implements DeviceChannel {

    static final int MAX_QUEUED_EVENTS = 200;

    private final Map<Long, Signal> signals = new ConcurrentHashMap<>();
    private final DeviceEventStore events;
    private volatile Consumer<Long> remoteWake;

    /** 进程内事件队列（单实例 / 测试） */
    public PollingDeviceChannel() {
        this(new InMemoryDeviceEventStore());
    }

    public PollingDeviceChannel(DeviceEventStore events) {
        this.events = events;
    }

    /** 跨实例唤醒发布器（{@link RedisDeviceWakeBus} 设置；null = 只唤醒本实例） */
    public void setRemoteWake(Consumer<Long> remoteWake) {
        this.remoteWake = remoteWake;
    }

    public DeviceEventStore eventStore() {
        return events;
    }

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
        try {
            int dropped = events.offer(target.deviceId(), event, MAX_QUEUED_EVENTS);
            if (dropped > 0) {
                log.warn("[device] 设备 {} 事件队列已满，丢弃最旧事件 {} 条", target.deviceCode(), dropped);
            }
        } catch (RuntimeException e) {
            // 与 DeviceChannel 约定一致：下发失败不影响业务（事件 QoS 0，业务层重发）
            log.warn("[device] 设备 {} 事件 {} 入队失败：{}", target.deviceCode(), event.msgId(), e.getMessage());
        }
        wake(target.deviceId());
        wake(target.parentDeviceId());
    }

    @Override
    public void onRevoked(DeviceTarget target) {
        try {
            events.clear(target.deviceId());
        } catch (RuntimeException e) {
            log.warn("[device] 清理设备 {} 事件队列失败：{}", target.deviceCode(), e.getMessage());
        }
        wake(target.deviceId());
    }

    /** 取走这些设备排队的事件（按设备分组） */
    public Map<Long, List<DeviceEventMessage>> drainEvents(Collection<Long> deviceIds) {
        return events.drain(deviceIds);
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
        if (deviceId == null) {
            return;
        }
        signal(deviceId).bump();
        Consumer<Long> remote = remoteWake;
        if (remote != null) {
            remote.accept(deviceId);
        }
    }

    /** 只唤醒本实例上的长轮询（收到其他实例的唤醒消息时） */
    public void wakeLocal(Long deviceId) {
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
