package cn.iocoder.yudao.module.device.service;

import cn.iocoder.yudao.framework.store.core.util.StoreUtils;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.module.platform.service.agent.PlatformAgentService;
import cn.iocoder.yudao.module.store.dal.dataobject.RoomDO;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import cn.iocoder.yudao.module.store.dal.mysql.RoomMapper;
import cn.iocoder.yudao.module.store.dal.mysql.StoreMapper;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.function.Supplier;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.device.enums.DeviceErrorCodes.AGENT_STORE_INVALID;

/**
 * 代理商登记设备（E4）：平台代理商门户为名下品牌的门店登记设备（网关、继电器、播放盒、打印机等）。
 * <ul>
 *     <li>权限：调用方是平台租户（控制器校验）；登记须代理商有实施权限且品牌在名下（{@link PlatformAgentService#checkImplement}），
 *     查询只要求品牌在名下</li>
 *     <li>执行：切到品牌租户（TenantUtils.execute，与代理商开店向导相同）→ 校验门店属于该品牌 → 切到该门店上下文，
 *     复用设备模块的注册（{@link DeviceRegistryService#register}，一机一密钥，密钥只返回这一次）</li>
 *     <li>只返回设备基本信息（不含影子期望 / 上报状态），吊销、轮换密钥仍由品牌在设备页操作</li>
 * </ul>
 */
@Service
public class AgentDeviceService {

    @Resource
    private PlatformAgentService agentDevicePlatformAgentService;
    @Resource
    private DeviceRegistryService agentDeviceRegistryService;
    @Resource
    private StoreMapper agentDeviceStoreMapper;
    @Resource
    private RoomMapper agentDeviceRoomMapper;

    public record StoreItem(Long id, String code, String name, Integer status, String timezone) {
    }

    public record RoomItem(Long id, String roomNo, String name, String roomType) {
    }

    public record DeviceItem(Long id, String deviceCode, String deviceType, String name, Long roomId, String status,
                             boolean online, LocalDateTime lastSeenAtUtc, String firmwareVersion) {
    }

    public List<StoreItem> stores(Long brandTenantId) {
        agentDevicePlatformAgentService.checkMyBrand(brandTenantId);
        return TenantUtils.execute(brandTenantId, () -> agentDeviceStoreMapper.selectList().stream()
                .sorted(Comparator.comparing(StoreDO::getId))
                .map(s -> new StoreItem(s.getId(), s.getCode(), s.getName(), s.getStatus(), s.getTimezone()))
                .toList());
    }

    public List<RoomItem> rooms(Long brandTenantId, Long storeId) {
        agentDevicePlatformAgentService.checkMyBrand(brandTenantId);
        return inBrandStore(brandTenantId, storeId, () -> agentDeviceRoomMapper.selectList().stream()
                .sorted(Comparator.comparing(RoomDO::getRoomNo, Comparator.nullsLast(Comparator.naturalOrder())))
                .map(r -> new RoomItem(r.getId(), r.getRoomNo(), r.getName(), r.getRoomType()))
                .toList());
    }

    public List<DeviceItem> devices(Long brandTenantId, Long storeId) {
        agentDevicePlatformAgentService.checkMyBrand(brandTenantId);
        return inBrandStore(brandTenantId, storeId, () -> agentDeviceRegistryService.list(null, null).stream()
                .map(v -> new DeviceItem(v.id(), v.deviceCode(), v.deviceType(), v.name(), v.roomId(), v.status(),
                        v.online(), v.lastSeenAtUtc(), v.firmwareVersion()))
                .toList());
    }

    public DeviceRegistryService.Credential register(Long brandTenantId, Long storeId, DeviceRegistryService.RegisterReq req) {
        agentDevicePlatformAgentService.checkImplement(brandTenantId);
        return inBrandStore(brandTenantId, storeId, () -> agentDeviceRegistryService.register(req));
    }

    /** 切到品牌租户，校验门店属于该品牌，再切到门店上下文执行 */
    private <T> T inBrandStore(Long brandTenantId, Long storeId, Supplier<T> action) {
        return TenantUtils.execute(brandTenantId, () -> {
            StoreDO store = storeId == null ? null : agentDeviceStoreMapper.selectById(storeId);
            if (store == null) {
                throw exception(AGENT_STORE_INVALID);
            }
            return StoreUtils.execute(store.getId(), action);
        });
    }

}
