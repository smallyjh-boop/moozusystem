package cn.iocoder.yudao.module.device.service;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.device.dal.dataobject.DeviceDO;
import cn.iocoder.yudao.module.device.dal.mysql.DeviceMapper;
import cn.iocoder.yudao.module.device.enums.DeviceType;
import cn.iocoder.yudao.module.device.framework.DeviceCrypto;
import cn.iocoder.yudao.module.device.framework.DeviceProperties;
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
 */
@Service
public class GatewayGuestPassService {

    @Resource
    private DeviceMapper deviceMapper;
    @Resource
    private DeviceProperties deviceProperties;

    /**
     * @param expiresAtMs 过期时间（UTC 毫秒）；调用方取 min(顾客会话令牌过期, 24 小时)
     * @return 凭证；门店没有网关时 null
     */
    public String issue(Long roomId, Long sessionId, long expiresAtMs) {
        if (StrUtil.isBlank(deviceProperties.getMasterKey()) || roomId == null || sessionId == null) {
            return null;
        }
        DeviceDO gateway = pickGateway(deviceMapper.selectActiveByType(DeviceType.GATEWAY.name()));
        if (gateway == null) {
            return null;
        }
        Long tenantId = TenantContextHolder.getRequiredTenantId();
        Long storeId = StoreContextHolder.getRequiredStoreId();
        String secret = DeviceCrypto.deriveSecret(deviceProperties.getMasterKey(), tenantId, storeId,
                gateway.getDeviceCode(), gateway.getSecretVersion());
        return GuestOfflinePassCrypto.sign(secret, new GuestOfflinePassCrypto.Pass(tenantId, storeId,
                gateway.getDeviceCode(), sessionId, roomId, expiresAtMs));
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
