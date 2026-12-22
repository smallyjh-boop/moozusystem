package cn.iocoder.yudao.module.device.service;

import cn.hutool.core.util.IdUtil;
import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.framework.store.core.util.StoreUtils;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.device.channel.DeviceChannel;
import cn.iocoder.yudao.module.device.dal.dataobject.DeviceDO;
import cn.iocoder.yudao.module.device.dal.dataobject.DeviceShadowDO;
import cn.iocoder.yudao.module.device.dal.mysql.DeviceMapper;
import cn.iocoder.yudao.module.device.enums.DeviceType;
import cn.iocoder.yudao.module.device.framework.DeviceCrypto;
import cn.iocoder.yudao.module.device.framework.DeviceProperties;
import cn.iocoder.yudao.module.device.framework.GuestBaseUrls;
import cn.iocoder.yudao.module.store.dal.dataobject.RoomDO;
import cn.iocoder.yudao.module.store.dal.mysql.RoomMapper;
import jakarta.annotation.Resource;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.*;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.device.enums.DeviceErrorCodes.*;

/**
 * 设备注册、吊销、密钥轮换、在线状态。门店级（看板汇总除外）。
 *
 * 一机一密钥：设备密钥由主密钥派生（不入库），注册 / 轮换时只返回一次；吊销不可恢复（换机重新注册）。
 */
@Service
@Slf4j
public class DeviceRegistryService {

    @Resource
    private DeviceMapper deviceMapper;
    @Resource
    private DeviceShadowService shadowService;
    @Resource
    private RoomMapper roomMapper;
    @Resource
    private DeviceChannel deviceChannel;
    @Resource
    private DeviceProperties deviceProperties;
    @Resource
    private DeviceStoreClock clock;
    @Resource
    private TransactionTemplate transactionTemplate;

    @Data
    public static class RegisterReq {
        /** 为空则自动生成 */
        private String deviceCode;
        private String deviceType;
        private String name;
        private Long roomId;
        /** 上级网关（按编号） */
        private String parentDeviceCode;
        /** 预留：设备证书指纹 / 序列号（mTLS 一机一证） */
        private String certFingerprint;
        private String certSerial;
    }

    /** 注册结果：密钥只在这里出现一次 */
    public record Credential(Long id, String deviceCode, String deviceType, Long tenantId, Long storeId,
                             int secretVersion, String secret) {
    }

    public Credential register(RegisterReq req) {
        DeviceType type = DeviceType.parse(req.getDeviceType());
        if (type == null) {
            throw exception(DEVICE_TYPE_INVALID, req.getDeviceType());
        }
        String code = StrUtil.isBlank(req.getDeviceCode())
                ? type.name().toLowerCase() + "-" + IdUtil.fastSimpleUUID().substring(0, 12) : req.getDeviceCode().trim();
        if (code.length() > 64 || !code.matches("[A-Za-z0-9._-]+")) {
            throw exception(DEVICE_TYPE_INVALID, "设备编号只能包含字母、数字、点、下划线、短横线，最长 64");
        }
        if (req.getRoomId() != null) {
            RoomDO room = roomMapper.selectById(req.getRoomId());
            if (room == null) {
                throw exception(DEVICE_ROOM_INVALID);
            }
        }
        Long parentId = null;
        if (StrUtil.isNotBlank(req.getParentDeviceCode())) {
            DeviceDO parent = deviceMapper.selectByCode(req.getParentDeviceCode());
            if (parent == null || parent.isRevoked() || !DeviceType.GATEWAY.name().equals(parent.getDeviceType())) {
                throw exception(DEVICE_PARENT_INVALID);
            }
            parentId = parent.getId();
        }
        DeviceDO d = new DeviceDO();
        d.setDeviceCode(code);
        d.setDeviceType(type.name());
        d.setName(StrUtil.blankToDefault(req.getName(), code));
        d.setRoomId(req.getRoomId());
        d.setParentDeviceId(parentId);
        d.setStatus(DeviceDO.STATUS_ACTIVE);
        d.setSecretVersion(1);
        d.setCertFingerprint(req.getCertFingerprint());
        d.setCertSerial(req.getCertSerial());
        d.setCertRevoked(false);
        d.setRegisteredAtUtc(clock.nowUtc());
        try {
            transactionTemplate.executeWithoutResult(status -> {
                deviceMapper.insert(d);
                shadowService.createShadow(d.getId());
            });
        } catch (DuplicateKeyException e) {
            throw exception(DEVICE_CODE_DUPLICATE, code);
        }
        return credential(deviceMapper.selectById(d.getId()));
    }

    /** 吊销：设备（及其密钥 / 证书）立即失效，之后一切请求被拒；不可恢复 */
    public DeviceDO revoke(Long id, String reason) {
        DeviceDO d = validateExists(id);
        if (deviceMapper.revoke(id, StrUtil.maxLength(StrUtil.blankToDefault(reason, "未填写"), 250),
                clock.nowUtc()) == 1) {
            deviceChannel.onRevoked(DeviceShadowService.target(d));
        }
        return deviceMapper.selectById(id);
    }

    /** 轮换密钥：版本 +1，旧密钥立即失效，返回新密钥（只出现一次） */
    public Credential rotateKey(Long id) {
        DeviceDO d = validateExists(id);
        if (d.isRevoked() || deviceMapper.rotateKey(id) != 1) {
            throw exception(DEVICE_REVOKED, d.getDeviceCode());
        }
        return credential(deviceMapper.selectById(id));
    }

    private Credential credential(DeviceDO d) {
        Long tenantId = TenantContextHolder.getRequiredTenantId();
        Long storeId = StoreContextHolder.getRequiredStoreId();
        String secret = DeviceCrypto.deriveSecret(requireMasterKey(), tenantId, storeId, d.getDeviceCode(),
                d.getSecretVersion());
        return new Credential(d.getId(), d.getDeviceCode(), d.getDeviceType(), tenantId, storeId, d.getSecretVersion(),
                secret);
    }

    private String requireMasterKey() {
        if (StrUtil.isBlank(deviceProperties.getMasterKey())) {
            throw exception(DEVICE_AUTH_FAILED, "云端未配置设备主密钥");
        }
        return deviceProperties.getMasterKey();
    }

    public DeviceDO validateExists(Long id) {
        DeviceDO d = deviceMapper.selectById(id);
        if (d == null) {
            throw exception(DEVICE_NOT_EXISTS);
        }
        return d;
    }

    public DeviceDO getByCode(String code) {
        return deviceMapper.selectByCode(code);
    }

    // ==================== 在线状态 ====================

    /** 记一次心跳（节流写库） */
    public void touch(DeviceDO d, String via) {
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        deviceMapper.touch(d.getId(), now, now.minusNanos(deviceProperties.getTouchIntervalMs() * 1_000_000), via);
    }

    /**
     * 网关上报的店内访问地址（G2）：只存私网 IPv4 地址（{@link GuestBaseUrls}），变化才写库。
     * reported == null（老网关没带这个字段）不变；空串或不合规的地址清空
     */
    public void updateGuestBaseUrl(DeviceDO d, String reported) {
        if (reported == null || !DeviceType.GATEWAY.name().equals(d.getDeviceType())) {
            return;
        }
        String url = GuestBaseUrls.normalize(reported);
        if (Objects.equals(url, d.getGuestBaseUrl())) {
            return;
        }
        if (url == null && !reported.isBlank()) {
            log.warn("[guestBaseUrl] 网关 {} 上报的店内访问地址不是私网地址，不下发：{}", d.getDeviceCode(), reported);
        }
        deviceMapper.updateGuestBaseUrl(d.getId(), url);
        d.setGuestBaseUrl(url);
    }

    /** 记下网关的外网出口地址，变化才写库 */
    public void updateEgressIp(DeviceDO d, String ip) {
        if (ip == null || ip.isBlank() || ip.length() > 64 || !DeviceType.GATEWAY.name().equals(d.getDeviceType())
                || ip.equals(d.getEgressIp())) {
            return;
        }
        deviceMapper.updateEgressIp(d.getId(), ip);
        d.setEgressIp(ip);
    }

    public boolean isOnline(DeviceDO d) {
        return !d.isRevoked() && d.getLastSeenAtUtc() != null && d.getLastSeenAtUtc()
                .plusNanos(deviceProperties.getOfflineAfterMs() * 1_000_000).isAfter(LocalDateTime.now(ZoneOffset.UTC));
    }

    /** 设备视图（后台列表、房态） */
    public record DeviceView(Long id, String deviceCode, String deviceType, String name, Long roomId,
                             Long parentDeviceId, String status, boolean online, LocalDateTime lastSeenAtUtc,
                             String lastSeenVia, String firmwareVersion, Integer secretVersion, String certFingerprint,
                             Boolean certRevoked, LocalDateTime revokedAtUtc, String revokeReason,
                             Map<String, Object> desired, Long desiredVersion, Map<String, Object> reported,
                             Long reportedVersion, Boolean inSync, Integer sendCount) {
    }

    public List<DeviceView> list(String deviceType, Long roomId) {
        List<DeviceDO> devices = deviceMapper.selectListOrdered().stream()
                .filter(d -> deviceType == null || deviceType.equals(d.getDeviceType()))
                .filter(d -> roomId == null || roomId.equals(d.getRoomId())).toList();
        return views(devices);
    }

    public DeviceView view(Long id) {
        return views(List.of(validateExists(id))).getFirst();
    }

    private List<DeviceView> views(List<DeviceDO> devices) {
        Map<Long, DeviceShadowDO> shadows = new HashMap<>();
        shadowService.listByDevices(devices.stream().map(DeviceDO::getId).toList())
                .forEach(s -> shadows.put(s.getDeviceId(), s));
        List<DeviceView> out = new ArrayList<>();
        for (DeviceDO d : devices) {
            DeviceShadowDO s = shadows.get(d.getId());
            out.add(new DeviceView(d.getId(), d.getDeviceCode(), d.getDeviceType(), d.getName(), d.getRoomId(),
                    d.getParentDeviceId(), d.getStatus(), isOnline(d), d.getLastSeenAtUtc(), d.getLastSeenVia(),
                    d.getFirmwareVersion(), d.getSecretVersion(), d.getCertFingerprint(), d.getCertRevoked(),
                    d.getRevokedAtUtc(), d.getRevokeReason(),
                    s == null ? Map.of() : DeviceShadowService.parse(s.getDesiredJson()),
                    s == null ? null : s.getDesiredVersion(),
                    s == null ? Map.of() : DeviceShadowService.parse(s.getReportedJson()),
                    s == null ? null : s.getReportedVersion(), s == null ? null : s.getInSync(),
                    s == null ? null : s.getSendCount()));
        }
        return out;
    }

    /** 门店在线汇总（平台 / 品牌看板） */
    public record StoreOnlineSummary(Long storeId, int total, int online, int offline, int revoked, int outOfSync,
                                     Map<String, int[]> byType) {
    }

    /** 当前门店的在线汇总 */
    public StoreOnlineSummary summary() {
        Long storeId = StoreContextHolder.getRequiredStoreId();
        List<DeviceView> views = list(null, null);
        int online = 0;
        int revoked = 0;
        int outOfSync = 0;
        Map<String, int[]> byType = new TreeMap<>();
        for (DeviceView v : views) {
            int[] c = byType.computeIfAbsent(v.deviceType(), k -> new int[2]);
            if (DeviceDO.STATUS_REVOKED.equals(v.status())) {
                revoked++;
                continue;
            }
            if (v.online()) {
                online++;
                c[0]++;
            } else {
                c[1]++;
            }
            if (Boolean.FALSE.equals(v.inSync())) {
                outOfSync++;
            }
        }
        int active = views.size() - revoked;
        return new StoreOnlineSummary(storeId, views.size(), online, active - online, revoked, outOfSync, byType);
    }

    /** 多门店汇总：逐店切换门店上下文（调用方已按可访问门店过滤） */
    public List<StoreOnlineSummary> summaries(Collection<Long> storeIds) {
        List<StoreOnlineSummary> out = new ArrayList<>();
        for (Long storeId : storeIds) {
            out.add(StoreUtils.execute(storeId, this::summary));
        }
        return out;
    }

}
