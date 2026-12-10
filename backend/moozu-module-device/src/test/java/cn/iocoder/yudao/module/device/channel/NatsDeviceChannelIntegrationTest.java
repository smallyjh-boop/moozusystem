package cn.iocoder.yudao.module.device.channel;

import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.module.device.framework.DeviceProperties;
import org.eclipse.paho.client.mqttv3.*;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

import java.io.File;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/**
 * NATS 通道集成测试（可选，CI 默认跳过）。开启方式（二选一）：
 * <ul>
 *     <li>MOOZU_NATS_IT=1：测试自己用 Go 编译 realtime-poc 的嵌入式 NATS（JetStream + MQTT）并在 11883 端口启动</li>
 *     <li>再设 MOOZU_NATS_MQTT_URL=tcp://host:port：连接已有的 nats-server（需开启 JetStream 与 MQTT）</li>
 * </ul>
 * 验证：期望状态以保留消息发布，设备之后才上线（clean session）仍能收到最新值；QoS0 事件在线可达；
 * 设备上行 reported 经通道解析主题交给处理器；吊销清掉保留消息。
 */
@EnabledIfEnvironmentVariable(named = "MOOZU_NATS_IT", matches = "1")
class NatsDeviceChannelIntegrationTest {

    static Process broker;
    static String url;

    @BeforeAll
    static void startBroker() throws Exception {
        url = System.getenv("MOOZU_NATS_MQTT_URL");
        if (url != null && !url.isBlank()) {
            return;
        }
        File poc = new File("../../realtime-poc").getCanonicalFile();
        Path dir = Files.createTempDirectory("moozu-nats-it");
        File bin = dir.resolve("rtpoc").toFile();
        Process build = new ProcessBuilder("go", "build", "-o", bin.getPath(), "./cmd/rtpoc").directory(poc)
                .inheritIO().start();
        assertEquals(0, build.waitFor(), "go build realtime-poc 失败");
        broker = new ProcessBuilder(bin.getPath(), "broker", "-nats-port", "14222", "-mqtt-port", "11883",
                "-http-port", "18222", "-store-dir", dir.resolve("js").toString())
                .redirectErrorStream(true).redirectOutput(dir.resolve("broker.log").toFile()).start();
        url = "tcp://127.0.0.1:11883";
        for (int i = 0; i < 100; i++) {
            try (Socket ignored = new Socket("127.0.0.1", 11883)) {
                return;
            } catch (Exception e) {
                Thread.sleep(100);
            }
        }
        fail("NATS MQTT 端口未就绪");
    }

    @AfterAll
    static void stopBroker() {
        if (broker != null) {
            broker.destroy();
        }
    }

    private NatsDeviceChannel channel(BlockingQueue<String[]> uplinks) {
        DeviceProperties.Nats cfg = new DeviceProperties.Nats();
        cfg.setMqttUrl(url);
        cfg.setClientId("moozu-cloud-it-" + System.nanoTime());
        NatsDeviceChannel ch = new NatsDeviceChannel(cfg, new PollingDeviceChannel());
        ch.setUplinkHandler((tenantId, storeId, code, kind, topic, payload) ->
                uplinks.add(new String[]{String.valueOf(tenantId), String.valueOf(storeId), code, kind,
                        new String(payload, StandardCharsets.UTF_8)}));
        ch.start();
        assertTrue(ch.isConnected());
        return ch;
    }

    private static MqttClient device(String id, BlockingQueue<String[]> received) throws MqttException {
        MqttClient c = new MqttClient(url, id, new MemoryPersistence());
        MqttConnectOptions o = new MqttConnectOptions();
        o.setMqttVersion(MqttConnectOptions.MQTT_VERSION_3_1_1);
        o.setCleanSession(true);
        c.setCallback(new MqttCallback() {
            public void connectionLost(Throwable cause) {
            }

            public void messageArrived(String topic, MqttMessage message) {
                received.add(new String[]{topic, new String(message.getPayload(), StandardCharsets.UTF_8),
                        String.valueOf(message.isRetained())});
            }

            public void deliveryComplete(IMqttDeliveryToken token) {
            }
        });
        c.connect(o);
        return c;
    }

    @Test
    void retainedDesiredEventsAndUplink() throws Exception {
        BlockingQueue<String[]> uplinks = new ArrayBlockingQueue<>(100);
        try (NatsDeviceChannel ch = channel(uplinks)) {
            DeviceChannel.DeviceTarget relay = new DeviceChannel.DeviceTarget(7L, 8L, 1L, "relay-it", null);
            // 1. 设备离线时下发两版期望状态：上线后只拿到最新一版（保留消息）
            ch.publishDesired(relay, 1, Map.of("power", true));
            ch.publishDesired(relay, 2, Map.of("power", false));
            Thread.sleep(300);
            BlockingQueue<String[]> rx = new ArrayBlockingQueue<>(100);
            MqttClient dev = device("relay-it", rx);
            dev.subscribe("moozu/7/8/relay-it/+", 0);
            String[] got = rx.poll(5, TimeUnit.SECONDS);
            assertNotNull(got, "上线后收到保留的期望状态");
            assertEquals("moozu/7/8/relay-it/desired", got[0]);
            assertEquals("true", got[2]);
            Map<String, Object> msg = JsonUtils.parseMap(got[1]);
            assertEquals(2, ((Number) msg.get("version")).intValue());
            assertEquals(Map.of("power", false), msg.get("desired"));
            // 2. 在线时的 QoS0 事件
            ch.sendEvent(relay, new DeviceChannel.DeviceEventMessage("m1", "printer.print", Map.of("text", "hi"), 1));
            got = rx.poll(5, TimeUnit.SECONDS);
            assertNotNull(got);
            assertEquals("moozu/7/8/relay-it/event", got[0]);
            assertTrue(got[1].contains("\"msgId\":\"m1\""));
            // 3. 上行：通道按主题解析租户 / 门店 / 设备 / 类型
            dev.publish("moozu/7/8/relay-it/reported", "{\"ts\":1}".getBytes(StandardCharsets.UTF_8), 0, true);
            String[] up = uplinks.poll(5, TimeUnit.SECONDS);
            assertNotNull(up, "云端收到上行");
            assertArrayEquals(new String[]{"7", "8", "relay-it", "reported", "{\"ts\":1}"}, up);
            dev.disconnect();
            dev.close();
            // 4. 吊销：保留消息被清掉，新连接收不到期望状态
            ch.onRevoked(relay);
            Thread.sleep(300);
            BlockingQueue<String[]> rx2 = new ArrayBlockingQueue<>(10);
            MqttClient dev2 = device("relay-it-2", rx2);
            dev2.subscribe("moozu/7/8/relay-it/desired", 0);
            assertNull(rx2.poll(1, TimeUnit.SECONDS), "吊销后不再保留期望状态");
            dev2.disconnect();
            dev2.close();
            // 清理设备的保留 reported
            MqttClient cleaner = device("cleaner", new ArrayBlockingQueue<>(10));
            cleaner.publish("moozu/7/8/relay-it/reported", new byte[0], 0, true);
            cleaner.disconnect();
            cleaner.close();
        }
    }

}
