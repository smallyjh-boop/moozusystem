package cn.iocoder.yudao.module.device.channel;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.module.device.framework.DeviceProperties;
import lombok.extern.slf4j.Slf4j;
import org.eclipse.paho.client.mqttv3.*;
import org.eclipse.paho.client.mqttv3.persist.MemoryPersistence;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.*;

/**
 * NATS 内置 MQTT（3.1.1）通道。按 realtime-poc 压测结论分层：
 * <ul>
 *     <li>期望状态：{prefix}/{租户}/{门店}/{设备}/desired，QoS 1 发布 + <b>保留消息</b>（设备 clean session 订阅，
 *     随时上线都能拿到最新值）；送达靠影子对账兜底，不用"全 QoS 1 持久会话"（NATS 上每个 QoS1 订阅是一个 JetStream 消费者，扛不住规模）</li>
 *     <li>事件：{prefix}/…/event，QoS 0，业务层带同一消息 ID 重发、设备按 ID 幂等</li>
 *     <li>上行：设备发 reported（保留）/ hb / uplink，遗嘱 status=offline（保留）；消息体是签名信封
 *     {"ts","nonce","sign","body":"&lt;JSON 字符串&gt;"}，云端用与 HTTP 相同的设备密钥验签（不依赖 Broker 的连接认证）</li>
 * </ul>
 * 云端不能用 NATS 核心协议直接发给 MQTT 设备（只算 QoS 0，离线的持久会话收不到），所以云端也以 MQTT 客户端身份连接。
 * 期望状态同时唤醒本节点的长轮询（HTTP 降级通道始终可用）。
 * 未做：Broker 侧按设备的连接认证与主题 ACL（NATS auth callout）、多节点共享订阅、TLS。
 */
@Slf4j
public class NatsDeviceChannel implements DeviceChannel, MqttCallbackExtended, AutoCloseable {

    public static final String KIND_DESIRED = "desired";
    public static final String KIND_EVENT = "event";

    private final DeviceProperties.Nats config;
    private final PollingDeviceChannel polling;
    private final ExecutorService executor;
    private volatile MqttUplinkHandler handler;
    private MqttClient client;

    public NatsDeviceChannel(DeviceProperties.Nats config, PollingDeviceChannel polling) {
        this.config = config;
        this.polling = polling;
        this.executor = new ThreadPoolExecutor(2, 2, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(10_000),
                r -> {
                    Thread t = new Thread(r, "moozu-device-mqtt-uplink");
                    t.setDaemon(true);
                    return t;
                }, new ThreadPoolExecutor.DiscardOldestPolicy());
    }

    public void setUplinkHandler(MqttUplinkHandler handler) {
        this.handler = handler;
    }

    /** 连接（失败不阻止启动：后台自动重连，期间期望状态靠对账重发、设备可走 HTTP 降级） */
    public void start() {
        try {
            client = new MqttClient(config.getMqttUrl(), config.getClientId(), new MemoryPersistence());
            client.setCallback(this);
            client.connect(options());
            subscribe();
            log.info("[device] NATS MQTT 通道已连接 {}", config.getMqttUrl());
        } catch (MqttException e) {
            log.warn("[device] NATS MQTT 首次连接失败（{}），后台重试：{}", config.getMqttUrl(), e.getMessage());
            Thread retry = new Thread(this::retryConnect, "moozu-device-mqtt-connect");
            retry.setDaemon(true);
            retry.start();
        }
    }

    private void retryConnect() {
        while (client != null && !client.isConnected()) {
            try {
                Thread.sleep(3_000);
                client.connect(options());
                subscribe();
                log.info("[device] NATS MQTT 通道已连接 {}", config.getMqttUrl());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            } catch (MqttException e) {
                log.debug("[device] NATS MQTT 重连失败：{}", e.getMessage());
            }
        }
    }

    private MqttConnectOptions options() {
        MqttConnectOptions o = new MqttConnectOptions();
        o.setMqttVersion(MqttConnectOptions.MQTT_VERSION_3_1_1);
        o.setCleanSession(true);
        o.setAutomaticReconnect(true);
        o.setKeepAliveInterval(30);
        o.setConnectionTimeout(5);
        if (StrUtil.isNotBlank(config.getUsername())) {
            o.setUserName(config.getUsername());
            o.setPassword(StrUtil.nullToEmpty(config.getPassword()).toCharArray());
        }
        return o;
    }

    private void subscribe() throws MqttException {
        String p = config.getTopicPrefix();
        client.subscribe(new String[]{p + "/+/+/+/reported", p + "/+/+/+/hb", p + "/+/+/+/uplink", p + "/+/+/+/status"},
                new int[]{0, 0, 0, 0});
    }

    public boolean isConnected() {
        return client != null && client.isConnected();
    }

    @Override
    public String name() {
        return "nats";
    }

    public String topic(DeviceTarget target, String kind) {
        return config.getTopicPrefix() + "/" + target.tenantId() + "/" + target.storeId() + "/" + target.deviceCode()
                + "/" + kind;
    }

    @Override
    public void publishDesired(DeviceTarget target, long version, Map<String, Object> desired) {
        Map<String, Object> msg = new LinkedHashMap<>();
        msg.put("deviceCode", target.deviceCode());
        msg.put("version", version);
        msg.put("desired", desired);
        msg.put("ts", System.currentTimeMillis());
        publish(topic(target, KIND_DESIRED), JsonUtils.toJsonByte(msg), 1, true);
        if (polling != null) {
            polling.publishDesired(target, version, desired);
        }
    }

    @Override
    public void sendEvent(DeviceTarget target, DeviceEventMessage event) {
        publish(topic(target, KIND_EVENT), JsonUtils.toJsonByte(event), 0, false);
    }

    @Override
    public void onRevoked(DeviceTarget target) {
        // 空的保留消息 = 删除该主题的保留消息
        publish(topic(target, KIND_DESIRED), new byte[0], 1, true);
        if (polling != null) {
            polling.onRevoked(target);
        }
    }

    private void publish(String topic, byte[] payload, int qos, boolean retained) {
        if (!isConnected()) {
            log.warn("[device] NATS MQTT 未连接，丢弃下发 {}（状态由对账重发，事件由业务层重发）", topic);
            return;
        }
        try {
            client.publish(topic, payload, qos, retained);
        } catch (MqttException e) {
            log.warn("[device] NATS MQTT 发布失败 {}：{}", topic, e.getMessage());
        }
    }

    // ==================== 回调 ====================

    @Override
    public void connectComplete(boolean reconnect, String serverURI) {
        if (reconnect) {
            try {
                subscribe(); // clean session：重连后重新订阅（设备的保留 reported 会重新送达）
            } catch (MqttException e) {
                log.warn("[device] NATS MQTT 重连后订阅失败：{}", e.getMessage());
            }
        }
    }

    @Override
    public void connectionLost(Throwable cause) {
        log.warn("[device] NATS MQTT 连接断开：{}", cause == null ? "" : cause.getMessage());
    }

    @Override
    public void messageArrived(String topic, MqttMessage message) {
        String[] parts = topic.split("/");
        if (parts.length != 5 || !parts[0].equals(config.getTopicPrefix())) {
            return;
        }
        Long tenantId;
        Long storeId;
        try {
            tenantId = Long.valueOf(parts[1]);
            storeId = Long.valueOf(parts[2]);
        } catch (NumberFormatException e) {
            return;
        }
        byte[] payload = message.getPayload();
        MqttUplinkHandler h = handler;
        if (h == null || payload.length == 0) {
            return;
        }
        executor.execute(() -> {
            try {
                h.onMqttMessage(tenantId, storeId, parts[3], parts[4], topic, payload);
            } catch (Exception e) {
                log.warn("[device] 处理 MQTT 上行 {} 失败：{}", topic, e.getMessage());
            }
        });
    }

    @Override
    public void deliveryComplete(IMqttDeliveryToken token) {
    }

    @Override
    public void close() {
        executor.shutdownNow();
        MqttClient c = client;
        client = null;
        if (c != null) {
            try {
                if (c.isConnected()) {
                    c.disconnect(1_000);
                }
                c.close(true);
            } catch (MqttException e) {
                log.debug("[device] 关闭 MQTT 客户端：{}", e.getMessage());
            }
        }
    }

    static String utf8(byte[] b) {
        return new String(b, StandardCharsets.UTF_8);
    }

}
