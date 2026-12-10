package cn.iocoder.yudao.module.device.channel;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;
import org.redisson.spring.data.connection.RedissonConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 多实例长轮询：两个 {@link PollingDeviceChannel}（各自一个 {@link RedisDeviceWakeBus}）共享一个 Redis，模拟两个后端实例。
 * 连本机 Redis（MOOZU_REDIS_HOST/PORT/DB，默认 127.0.0.1:6379 库 13）；连不上则跳过。
 */
class RedisPollingDeviceChannelTest {

    private static RedissonClient redisson;
    private static StringRedisTemplate template;

    private PollingDeviceChannel nodeA;
    private PollingDeviceChannel nodeB;
    private RedisDeviceWakeBus busA;
    private RedisDeviceWakeBus busB;
    private long gatewayId;
    private DeviceChannel.DeviceTarget relay;

    @BeforeAll
    static void connect() {
        try {
            Config cfg = new Config();
            cfg.useSingleServer()
                    .setAddress("redis://" + System.getenv().getOrDefault("MOOZU_REDIS_HOST", "127.0.0.1") + ":"
                            + System.getenv().getOrDefault("MOOZU_REDIS_PORT", "6379"))
                    .setDatabase(Integer.parseInt(System.getenv().getOrDefault("MOOZU_REDIS_DB", "13")))
                    .setRetryAttempts(0).setConnectTimeout(2_000);
            redisson = Redisson.create(cfg);
            template = new StringRedisTemplate(new RedissonConnectionFactory(redisson));
            template.afterPropertiesSet();
            template.hasKey("moozu:device:ping");
        } catch (RuntimeException e) {
            template = null;
        }
    }

    @AfterAll
    static void close() {
        if (redisson != null) {
            redisson.shutdown();
        }
    }

    @BeforeEach
    void setUp() {
        Assumptions.assumeTrue(template != null, "本机没有 Redis，跳过");
        nodeA = new PollingDeviceChannel(new RedisDeviceEventStore(template, 60_000));
        nodeB = new PollingDeviceChannel(new RedisDeviceEventStore(template, 60_000));
        busA = new RedisDeviceWakeBus(template, nodeA);
        busB = new RedisDeviceWakeBus(template, nodeB);
        busA.start();
        busB.start();
        long base = ThreadLocalRandom.current().nextLong(1_000_000_000L, 9_000_000_000L);
        gatewayId = base;
        relay = new DeviceChannel.DeviceTarget(1L, 2L, base + 1, "relay-1", base);
    }

    @AfterEach
    void tearDown() throws Exception {
        if (busA != null) {
            busA.close();
            busB.close();
        }
    }

    @Test
    void eventSentOnOneInstanceIsDrainedOnAnother() {
        nodeA.sendEvent(relay, new DeviceChannel.DeviceEventMessage("m1", "t", Map.of("a", 1), 1));
        nodeA.sendEvent(relay, new DeviceChannel.DeviceEventMessage("m1", "t", Map.of("a", 2), 2));
        nodeA.sendEvent(relay, new DeviceChannel.DeviceEventMessage("m2", "t", null, 3));
        Map<Long, List<DeviceChannel.DeviceEventMessage>> drained = nodeB.drainEvents(List.of(relay.deviceId(), gatewayId));
        assertEquals(List.of("m1", "m2"), drained.get(relay.deviceId()).stream().map(DeviceChannel.DeviceEventMessage::msgId).toList(),
                "同一消息 ID 重发只保留最新一份（排到队尾）");
        assertEquals(Map.of("a", 2), drained.get(relay.deviceId()).get(0).payload());
        assertFalse(drained.containsKey(gatewayId));
        assertTrue(nodeA.drainEvents(List.of(relay.deviceId())).isEmpty(), "取走后两个实例都看不到");

        for (int i = 0; i < PollingDeviceChannel.MAX_QUEUED_EVENTS + 20; i++) {
            nodeA.sendEvent(relay, new DeviceChannel.DeviceEventMessage("x" + i, "t", null, i));
        }
        List<DeviceChannel.DeviceEventMessage> list = nodeB.drainEvents(List.of(relay.deviceId())).get(relay.deviceId());
        assertEquals(PollingDeviceChannel.MAX_QUEUED_EVENTS, list.size());
        assertEquals("x20", list.getFirst().msgId(), "满了丢最旧的");

        nodeA.sendEvent(relay, new DeviceChannel.DeviceEventMessage("r1", "t", null, 1));
        nodeB.onRevoked(relay);
        assertTrue(nodeA.drainEvents(List.of(relay.deviceId())).isEmpty(), "吊销清空队列（任一实例）");
    }

    @Test
    void longPollOnOtherInstanceIsWokenImmediately() throws Exception {
        long seen = nodeB.generation(gatewayId);
        long start = System.currentTimeMillis();
        CompletableFuture<Boolean> waiter = CompletableFuture.supplyAsync(() -> nodeB.await(gatewayId, seen, 5_000));
        Thread.sleep(100);
        nodeA.publishDesired(relay, 1, Map.of("power", true)); // 下发在实例 A，网关长轮询挂在实例 B
        assertTrue(waiter.get(3, TimeUnit.SECONDS), "实例 B 上的上级网关长轮询被唤醒");
        assertTrue(System.currentTimeMillis() - start < 2_000, "经 Redis 发布订阅立即唤醒，而不是等超时");
    }

    @Test
    void concurrentDrainFromTwoInstancesDeliversEachEventOnce() throws Exception {
        int total = 150;
        for (int i = 0; i < total; i++) {
            nodeA.sendEvent(relay, new DeviceChannel.DeviceEventMessage("c" + i, "t", null, i));
        }
        ConcurrentLinkedQueue<String> got = new ConcurrentLinkedQueue<>();
        CyclicBarrier barrier = new CyclicBarrier(2);
        List<CompletableFuture<Void>> fs = new ArrayList<>();
        for (PollingDeviceChannel node : List.of(nodeA, nodeB)) {
            fs.add(CompletableFuture.runAsync(() -> {
                try {
                    barrier.await();
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
                for (int round = 0; round < 20; round++) {
                    node.drainEvents(List.of(relay.deviceId(), gatewayId)).values()
                            .forEach(l -> l.forEach(e -> got.add(e.msgId())));
                    if (round == 5) {
                        node.sendEvent(relay, new DeviceChannel.DeviceEventMessage("late-" + node.hashCode(), "t", null, 0));
                    }
                }
            }));
        }
        for (CompletableFuture<Void> f : fs) {
            f.get(10, TimeUnit.SECONDS);
        }
        got.addAll(nodeA.drainEvents(List.of(relay.deviceId())).getOrDefault(relay.deviceId(), List.of()).stream()
                .map(DeviceChannel.DeviceEventMessage::msgId).toList());
        Set<String> unique = new HashSet<>(got);
        assertEquals(got.size(), unique.size(), "没有事件被两个实例重复取到");
        assertEquals(total + 2, unique.size(), "没有事件丢失");
    }

}
