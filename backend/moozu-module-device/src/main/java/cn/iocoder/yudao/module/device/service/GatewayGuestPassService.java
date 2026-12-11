package cn.iocoder.yudao.module.device.service;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.device.dal.dataobject.DeviceDO;
import cn.iocoder.yudao.module.device.dal.mysql.DeviceMapper;
import cn.iocoder.yudao.module.device.enums.DeviceType;
import cn.iocoder.yudao.module.device.framework.DeviceCrypto;
import cn.iocoder.yudao.module.device.framework.DeviceProperties;
import cn.iocoder.yudao.module.device.framework.GuestBaseUrls;
import cn.iocoder.yudao.module.device.framework.GuestOfflinePassCrypto;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;

/**
 * 断网点单凭证签发（安全审查 G1）：顾客在线扫包房码时，用本门店网关的设备密钥（由主密钥派生，不入库）签一张只能给
 * 本包房当前会话点单的凭证，网关断网时用自己的设备密钥验签。门店级：调用方须在门店上下文内。
 *
 * <p>门店没有登记（未吊销的）网关、或云端没配设备主密钥时返回 null（顾客端不显示断网点单）。
 * 一店多台网关时取最近在线的那台（持租约的网关会持续轮询设备通道）。
 *
 * <p>G2：同时返回该网关上报的店内访问地址（只下发私网地址），顾客端在线点单失败时自动改走网关；
 * 网关断网、云端没有该包房会话（断网后才开台）时签发包房级凭证（{@link #issueRoomPass}）。
 */
@Service
public class GatewayGuestPassService {

    @Resource
    private DeviceMapper deviceMapper;
    @Resource
    private DeviceProperties deviceProperties;

    /**
     * 签发结果
     *
     * @param pass       断网点单凭证（请求头 X-Guest-Pass）
     * @param gatewayUrl 签发凭证的那台网关的店内访问地址（私网，如 http://192.168.1.2:8090）；网关没上报 / 不是私网时 null
     * @param expiresAtMs 过期时间（UTC 毫秒）
     */
    public record Issued(String pass, String gatewayUrl, long expiresAtMs) {
    }

    /**
     * @param expiresAtMs 过期时间（UTC 毫秒）；调用方取 min(顾客会话令牌过期, 24 小时)
     * @return 凭证；门店没有网关时 null
     */
    public String issue(Long roomId, Long sessionId, long expiresAtMs) {
        Issued r = issueForSession(roomId, sessionId, expiresAtMs);
        return r == null ? null : r.pass();
    }

    /** 会话凭证 + 网关店内地址；门店没有网关 / 没配主密钥时 null */
    public Issued issueForSession(Long roomId, Long sessionId, long expiresAtMs) {
        if (StrUtil.isBlank(deviceProperties.getMasterKey()) || roomId == null || sessionId == null) {
            return null;
        }
        DeviceDO gateway = pickGateway(deviceMapper.selectActiveByType(DeviceType.GATEWAY.name()));
        if (gateway == null) {
            return null;
        }
        Long tenantId = TenantContextHolder.getRequiredTenantId();
        Long storeId = StoreContextHolder.getRequiredStoreId();
        String pass = GuestOfflinePassCrypto.sign(gatewaySecret(gateway, tenantId, storeId),
                new GuestOfflinePassCrypto.Pass(tenantId, storeId, gateway.getDeviceCode(), sessionId, roomId, expiresAtMs));
        return new Issued(pass, GuestBaseUrls.normalize(gateway.getGuestBaseUrl()), expiresAtMs);
    }

    /**
     * 包房级凭证（G2）：调用方已确认门店网关离线、云端没有该包房的当前会话（断网后网关本地开台）。
     * 会话字段固定 LOCAL，有效期 {@code moozu.device.guest-room-pass-ttl-minutes}（默认 4 小时）。
     * 网关只在该包房当前会话是断网期间本地开台、云端还不知道、且签发时间不早于开台时间 - 容差时接受。
     *
     * @param nowMs 签发时间（UTC 毫秒，云端时钟；网关时钟锚定云端）
     */
    public Issued issueRoomPass(Long roomId, long nowMs) {
        if (StrUtil.isBlank(deviceProperties.getMasterKey()) || roomId == null) {
            return null;
        }
        DeviceDO gateway = pickGateway(deviceMapper.selectActiveByType(DeviceType.GATEWAY.name()));
        if (gateway == null) {
            return null;
        }
        Long tenantId = TenantContextHolder.getRequiredTenantId();
        Long storeId = StoreContextHolder.getRequiredStoreId();
        long exp = nowMs + Math.max(1, deviceProperties.getGuestRoomPassTtlMinutes()) * 60_000L;
        String pass = GuestOfflinePassCrypto.signRoom(gatewaySecret(gateway, tenantId, storeId),
                new GuestOfflinePassCrypto.RoomPass(tenantId, storeId, gateway.getDeviceCode(), roomId, exp, nowMs));
        return new Issued(pass, GuestBaseUrls.normalize(gateway.getGuestBaseUrl()), exp);
    }

    private String gatewaySecret(DeviceDO gateway, Long tenantId, Long storeId) {
        return DeviceCrypto.deriveSecret(deviceProperties.getMasterKey(), tenantId, storeId, gateway.getDeviceCode(),
                gateway.getSecretVersion());
    }

    static DeviceDO pickGateway(List<DeviceDO> gateways) {
        if (gateways == null || gateways.isEmpty()) {
            return null;
        }
        return gateways.stream()
                .max(Comparator.comparing((DeviceDO d) -> d.getLastSeenAtUtc() == null ? LocalDateTime.MIN : d.getLastSeenAtUtc())
                        .thenComparing(DeviceDO::getId, Comparator.nullsFirst(Comparator.naturalOrder())))
                .orElse(null);
    }

}
