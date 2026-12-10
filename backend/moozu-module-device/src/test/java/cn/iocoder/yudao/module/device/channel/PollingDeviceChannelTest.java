package cn.iocoder.yudao.module.device.channel;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** 长轮询通道：唤醒（含上级网关）、事件按消息 ID 去重、有界队列 */
class PollingDeviceChannelTest {

    private final PollingDeviceChannel channel = new PollingDeviceChannel();
    private final DeviceChannel.DeviceTarget relay = new DeviceChannel.DeviceTarget(1L, 2L, 10L, "relay-1", 9L);

    @Test
    void desiredWakesDeviceAndParent() throws Exception {
        long gParent = channel.generation(9L);
        CompletableFuture<Boolean> waiter = CompletableFuture.supplyAsync(() -> channel.await(9L, gParent, 5_000));
        Thread.sleep(50);
        channel.publishDesired(relay, 1, Map.of("power", true));
        assertTrue(waiter.get(2, TimeUnit.SECONDS), "上级网关的长轮询被唤醒");
        assertFalse(channel.await(9L, channel.generation(9L), 50), "没有新下发时超时返回 false");
    }

    @Test
    void eventsDedupByMsgIdAndBounded() {
        channel.sendEvent(relay, new DeviceChannel.DeviceEventMessage("m1", "t", Map.of("a", 1), 1));
        channel.sendEvent(relay, new DeviceChannel.DeviceEventMessage("m1", "t", Map.of("a", 2), 2));
        channel.sendEvent(relay, new DeviceChannel.DeviceEventMessage("m2", "t", null, 3));
        Map<Long, List<DeviceChannel.DeviceEventMessage>> drained = channel.drainEvents(List.of(10L, 11L));
        // 同一消息 ID 重发只保留最新一份（排到队尾）
        assertEquals(List.of("m1", "m2"), drained.get(10L).stream().map(DeviceChannel.DeviceEventMessage::msgId).toList());
        assertEquals(Map.of("a", 2), drained.get(10L).get(0).payload());
        assertTrue(channel.drainEvents(List.of(10L)).isEmpty(), "取走后清空");
        for (int i = 0; i < PollingDeviceChannel.MAX_QUEUED_EVENTS + 20; i++) {
            channel.sendEvent(relay, new DeviceChannel.DeviceEventMessage("x" + i, "t", null, i));
        }
        List<DeviceChannel.DeviceEventMessage> list = channel.drainEvents(List.of(10L)).get(10L);
        assertEquals(PollingDeviceChannel.MAX_QUEUED_EVENTS, list.size());
        assertEquals("x20", list.getFirst().msgId(), "满了丢最旧的");
    }

}
