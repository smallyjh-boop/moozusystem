package cn.iocoder.yudao.module.device.service;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.framework.store.core.util.StoreUtils;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.framework.common.util.servlet.ServletUtils;
import cn.iocoder.yudao.module.device.channel.DeviceChannel;
import cn.iocoder.yudao.module.device.channel.MqttUplinkHandler;
import cn.iocoder.yudao.module.device.channel.NatsDeviceChannel;
import cn.iocoder.yudao.module.device.channel.PollingDeviceChannel;
import cn.iocoder.yudao.module.device.dal.dataobject.DeviceDO;
import cn.iocoder.yudao.module.device.dal.dataobject.DeviceShadowDO;
import cn.iocoder.yudao.module.device.dal.mysql.DeviceMapper;
import cn.iocoder.yudao.module.device.framework.DeviceProperties;
import cn.iocoder.yudao.module.device.framework.DeviceSignatureVerifier;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.Resource;
import jakarta.servlet.http.HttpServletRequest;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.function.BiFunction;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.device.enums.DeviceErrorCodes.DEVICE_CHILD_NOT_ALLOWED;
import static cn.iocoder.yudao.module.device.enums.DeviceErrorCodes.DEVICE_REVOKED;

/**
 * 设备上行（HTTP 长轮询与 MQTT 共用）：轮询取期望状态与事件、上报状态、心跳、业务事件。
 * 调用时已处于设备所属租户、门店上下文（HTTP 由控制器在验签后切换，MQTT 由本类按主题切换）。
 *
 * 网关代管：挂在网关下的设备（parent_device_id = 网关）由网关代为轮询、上报、报心跳；网关被吊销则下级全部失联。
 */
@Slf4j
@Service
public class DeviceUplinkService implements MqttUplinkHandler {

    @Resource
    private DeviceMapper deviceMapper;
    @Resource
    private DeviceRegistryService registryService;
    @Resource
    private DeviceShadowService shadowService;
    @Resource
    private DeviceUpgradeService upgradeService;
    @Resource
    private PollingDeviceChannel pollingChannel;
    @Resource
    private DeviceChannel deviceChannel;
    @Resource
    private DeviceSignatureVerifier verifier;
    @Resource
    private DeviceStoreClock clock;
    @Resource
    private DeviceProperties deviceProperties;
    @Resource
    private ApplicationEventPublisher eventPublisher;
    @Resource
    private StringRedisTemplate stringRedisTemplate;

    @PostConstruct
    void registerMqttHandler() {
        if (deviceChannel instanceof NatsDeviceChannel nats) {
            nats.setUplinkHandler(this);
        }
    }

    // ==================== 请求 / 响应 ====================

    @Data
    public static class PollReq {
        /** 长轮询等待毫秒（0 = 立即返回） */
        private long waitMs;
        /** 设备编号 → 已收到的最高期望版本（本设备和代管的下级）；没给按 0（全部下发） */
        private Map<String, Long> known;
        /** 代管的下级中当前在线的（网关用） */
        private List<String> childrenOnline;
        /** 网关店内访问地址（G2）：null = 老网关没带（不变），空串 = 没有（清空）；只存私网地址 */
        private String guestBaseUrl;
    }

    public record ShadowItem(String deviceCode, String deviceType, Long roomId, long version,
                             Map<String, Object> desired) {
    }

    public record EventItem(String deviceCode, String msgId, String type, Object payload, long ts) {
    }

    public record PollResp(long serverTimeMs, boolean upgradeBlackout, List<ShadowItem> shadows,
                           List<EventItem> events, List<String> children) {
    }

    @Data
    public static class ReportItem {
        /** 为空表示设备本身 */
        private String deviceCode;
        private Map<String, Object> reported;
        /** 已应用到的期望版本 */
        private Long appliedVersion;
        /** 状态变化时间（毫秒；网关离线期间的变化补报时带真实时间） */
        private Long changedAtMs;
    }

    @Data
    public static class ReportReq {
        private List<ReportItem> reports;
    }

    public record ReportResult(String deviceCode, boolean accepted, boolean inSync, long desiredVersion,
                               long reportedVersion, Integer errorCode, String errorMsg) {
    }

    public record ReportResp(long serverTimeMs, List<ReportResult> results) {
    }

    @Data
    public static class HeartbeatReq {
        private String firmwareVersion;
        private List<String> childrenOnline;
        /** 同 {@link PollReq#getGuestBaseUrl()} */
        private String guestBaseUrl;
    }

    public record HeartbeatResp(long serverTimeMs, String deviceCode, boolean online) {
    }

    @Data
    public static class UplinkEventItem {
        private String deviceCode;
        private String msgId;
        private String type;
        private Object payload;
    }

    @Data
    public static class UplinkReq {
        private List<UplinkEventItem> events;
    }

    public record UplinkResp(List<String> accepted, List<String> duplicates) {
    }

    // ==================== 处理 ====================

    public PollResp poll(DeviceDO device, PollReq req, String via) {
        long wait = Math.max(0, Math.min(req.getWaitMs(), deviceProperties.getLongPollMaxMs()));
        long deadline = System.currentTimeMillis() + wait;
        List<DeviceDO> scope = scope(device);
        StoreDO store = clock.store(device.getStoreId());
        Map<String, Long> known = req.getKnown() == null ? Map.of() : req.getKnown();
        List<Long> ids = scope.stream().map(DeviceDO::getId).toList();
        Map<Long, DeviceDO> byId = new HashMap<>();
        scope.forEach(d -> byId.put(d.getId(), d));
        registryService.updateGuestBaseUrl(device, req.getGuestBaseUrl());
        registryService.updateEgressIp(device, ServletUtils.getClientIP());
        try {
            eventPublisher.publishEvent(new DevicePolledEvent(device));
        } catch (RuntimeException e) {
            log.warn("[device] 轮询收敛监听失败（不影响轮询）：{}", e.getMessage());
        }
        while (true) {
            heartbeat(device, req.getChildrenOnline(), scope, via);
            long gen = pollingChannel.generation(device.getId());
            List<DeviceShadowService.Delivery> deliveries = shadowService.pendingForPoll(scope, known, store);
            Map<Long, List<DeviceChannel.DeviceEventMessage>> events = pollingChannel.drainEvents(ids);
            long now = System.currentTimeMillis();
            if (!deliveries.isEmpty() || !events.isEmpty() || now >= deadline) {
                List<ShadowItem> shadows = deliveries.stream().map(d -> new ShadowItem(d.device().getDeviceCode(),
                        d.device().getDeviceType(), d.device().getRoomId(), d.version(), d.desired())).toList();
                List<EventItem> eventItems = new ArrayList<>();
                events.forEach((id, list) -> list.forEach(e -> eventItems.add(new EventItem(
                        byId.get(id).getDeviceCode(), e.msgId(), e.type(), e.payload(), e.ts()))));
                return new PollResp(now, clock.inUpgradeBlackout(store), shadows, eventItems,
                        scope.stream().filter(d -> !d.getId().equals(device.getId())).map(DeviceDO::getDeviceCode).toList());
            }
            pollingChannel.await(device.getId(), gen, Math.min(deadline - now, deviceProperties.getLongPollCheckMs()));
        }
    }

    public ReportResp report(DeviceDO device, ReportReq req) {
        List<ReportResult> results = new ArrayList<>();
        Instant cloudNow = clock.now();
        for (ReportItem item : req.getReports() == null ? List.<ReportItem>of() : req.getReports()) {
            String code = StrUtil.blankToDefault(item.getDeviceCode(), device.getDeviceCode());
            try {
                DeviceDO target = resolveTarget(device, code);
                Instant changedAt = item.getChangedAtMs() == null ? null : Instant.ofEpochMilli(item.getChangedAtMs());
                Map<String, Object> reported = item.getReported() == null ? Map.of() : item.getReported();
                DeviceShadowService.ReportResult r = shadowService.applyReport(target, reported, item.getAppliedVersion(),
                        changedAt);
                String fw = ShadowLogic.firmwareVersion(reported);
                if (fw != null) {
                    upgradeService.onFirmwareReported(target, fw);
                }
                results.add(new ReportResult(code, r.accepted(), r.inSync(), r.desiredVersion(), r.reportedVersion(),
                        null, null));
            } catch (ServiceException e) {
                results.add(new ReportResult(code, false, false, 0, 0, e.getCode(), e.getMessage()));
            }
        }
        registryService.touch(device, DeviceDO.VIA_POLLING);
        return new ReportResp(cloudNow.toEpochMilli(), results);
    }

    public HeartbeatResp heartbeat(DeviceDO device, HeartbeatReq req, String via) {
        heartbeat(device, req.getChildrenOnline(), scope(device), via);
        registryService.updateGuestBaseUrl(device, req.getGuestBaseUrl());
        registryService.updateEgressIp(device, ServletUtils.getClientIP());
        if (StrUtil.isNotBlank(req.getFirmwareVersion())) {
            upgradeService.onFirmwareReported(device, req.getFirmwareVersion());
        }
        return new HeartbeatResp(System.currentTimeMillis(), device.getDeviceCode(), true);
    }

    public UplinkResp uplink(DeviceDO device, UplinkReq req) {
        List<String> accepted = new ArrayList<>();
        List<String> duplicates = new ArrayList<>();
        for (UplinkEventItem e : req.getEvents() == null ? List.<UplinkEventItem>of() : req.getEvents()) {
            if (StrUtil.isBlank(e.getMsgId()) || e.getMsgId().length() > 64 || StrUtil.isBlank(e.getType())) {
                continue;
            }
            DeviceDO target = resolveTarget(device, StrUtil.blankToDefault(e.getDeviceCode(), device.getDeviceCode()));
            String key = "moozu:device:uplink:" + target.getTenantId() + ":" + target.getStoreId() + ":"
                    + target.getDeviceCode() + ":" + e.getMsgId();
            if (!Boolean.TRUE.equals(stringRedisTemplate.opsForValue().setIfAbsent(key, "1", Duration.ofMinutes(30)))) {
                duplicates.add(e.getMsgId());
                continue;
            }
            eventPublisher.publishEvent(new DeviceUplinkEvent(target.getTenantId(), target.getStoreId(), target.getId(),
                    target.getDeviceCode(), target.getDeviceType(), e.getMsgId(), e.getType(), e.getPayload()));
            accepted.add(e.getMsgId());
        }
        registryService.touch(device, DeviceDO.VIA_POLLING);
        return new UplinkResp(accepted, duplicates);
    }

    /** 下发事件（业务模块调用，如点歌层改走设备通道后） */
    public void sendEvent(DeviceDO device, String msgId, String type, Object payload) {
        deviceChannel.sendEvent(DeviceShadowService.target(device),
                new DeviceChannel.DeviceEventMessage(msgId, type, payload, System.currentTimeMillis()));
    }

    // ==================== HTTP 入口（验签 → 切换到设备所属门店 → 处理） ====================

    public PollResp pollHttp(HttpServletRequest request, byte[] body) {
        return http(request, body, PollReq.class, (d, r) -> poll(d, r, DeviceDO.VIA_POLLING));
    }

    public ReportResp reportHttp(HttpServletRequest request, byte[] body) {
        return http(request, body, ReportReq.class, this::report);
    }

    public HeartbeatResp heartbeatHttp(HttpServletRequest request, byte[] body) {
        return http(request, body, HeartbeatReq.class, (d, r) -> heartbeat(d, r, DeviceDO.VIA_POLLING));
    }

    public UplinkResp uplinkHttp(HttpServletRequest request, byte[] body) {
        return http(request, body, UplinkReq.class, this::uplink);
    }

    private <Q, R> R http(HttpServletRequest request, byte[] body, Class<Q> type, BiFunction<DeviceDO, Q, R> fn) {
        byte[] raw = body == null ? new byte[0] : body;
        DeviceSignatureVerifier.VerifiedDevice v = verifier.verifyHttp(request, raw);
        Q parsed = raw.length == 0 ? null : JsonUtils.parseObject(raw, type);
        Q req = parsed != null ? parsed : newInstance(type);
        return StoreUtils.execute(v.storeId(), () -> fn.apply(v.device(), req));
    }

    private static <Q> Q newInstance(Class<Q> type) {
        try {
            return type.getDeclaredConstructor().newInstance();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    // ==================== MQTT ====================

    @Override
    public void onMqttMessage(Long tenantId, Long storeId, String deviceCode, String kind, String topic, byte[] payload) {
        if ("status".equals(kind)) {
            // 遗嘱消息无法带有效签名（连接时生成，触发时已过时间窗），只记日志；在线判断以心跳超时为准
            log.info("[device] MQTT 遗嘱 {} = {}", topic, new String(payload, StandardCharsets.UTF_8));
            return;
        }
        Envelope env = JsonUtils.parseObjectQuietly(new String(payload, StandardCharsets.UTF_8), Envelope.class);
        if (env == null || env.getBody() == null || env.getTs() == null) {
            log.warn("[device] MQTT 上行 {} 不是签名信封，丢弃", topic);
            return;
        }
        byte[] body = env.getBody().getBytes(StandardCharsets.UTF_8);
        TenantUtils.execute(tenantId, () -> {
            DeviceSignatureVerifier.VerifiedDevice v;
            try {
                v = verifier.verify(tenantId, storeId, deviceCode, env.getTs(), env.getNonce(), env.getSign(), "MQTT",
                        topic, body);
            } catch (ServiceException e) {
                log.warn("[device] MQTT 上行 {} 验签失败：{}", topic, e.getMessage());
                return;
            }
            StoreUtils.execute(storeId, () -> {
                DeviceDO device = v.device();
                boolean wasOnline = registryService.isOnline(device);
                switch (kind) {
                    case "reported" -> report(device, JsonUtils.parseObject(env.getBody(), ReportReq.class));
                    case "hb" -> heartbeat(device, JsonUtils.parseObject(env.getBody(), HeartbeatReq.class),
                            DeviceDO.VIA_MQTT);
                    case "uplink" -> uplink(device, JsonUtils.parseObject(env.getBody(), UplinkReq.class));
                    default -> log.debug("[device] 未知 MQTT 上行 {}", topic);
                }
                registryService.touch(device, DeviceDO.VIA_MQTT);
                if (!wasOnline) {
                    // 离线 → 上线：立即重发未收敛的期望状态（不等对账周期）
                    resendPending(device);
                }
            });
        });
    }

    /** MQTT 上行签名信封：body 为 JSON 字符串原文（签名覆盖原文，避免 JSON 规范化差异） */
    @Data
    public static class Envelope {
        private Long ts;
        private String nonce;
        private String sign;
        private String body;
    }

    private void resendPending(DeviceDO device) {
        StoreDO store = clock.store(device.getStoreId());
        for (DeviceDO d : scope(device)) {
            DeviceShadowDO s = shadowService.get(d.getId());
            if (s != null && !Boolean.TRUE.equals(s.getInSync())) {
                shadowService.deliver(d, s.getDesiredVersion(), DeviceShadowService.parse(s.getDesiredJson()), store);
            }
        }
    }

    // ==================== 内部 ====================

    /** 本设备 + 代管的未吊销下级 */
    private List<DeviceDO> scope(DeviceDO device) {
        List<DeviceDO> out = new ArrayList<>();
        out.add(device);
        deviceMapper.selectChildren(device.getId()).stream().filter(d -> !d.isRevoked()).forEach(out::add);
        return out;
    }

    private DeviceDO resolveTarget(DeviceDO device, String code) {
        if (code.equals(device.getDeviceCode())) {
            return device;
        }
        DeviceDO child = deviceMapper.selectByCode(code);
        if (child == null || !device.getId().equals(child.getParentDeviceId())) {
            throw exception(DEVICE_CHILD_NOT_ALLOWED, code);
        }
        if (child.isRevoked()) {
            throw exception(DEVICE_REVOKED, code);
        }
        return child;
    }

    private void heartbeat(DeviceDO device, List<String> childrenOnline, List<DeviceDO> scope, String via) {
        registryService.touch(device, via);
        if (childrenOnline == null || childrenOnline.isEmpty()) {
            return;
        }
        Set<String> online = new HashSet<>(childrenOnline);
        for (DeviceDO d : scope) {
            if (!d.getId().equals(device.getId()) && online.contains(d.getDeviceCode())) {
                registryService.touch(d, DeviceDO.VIA_PARENT);
            }
        }
    }

}
