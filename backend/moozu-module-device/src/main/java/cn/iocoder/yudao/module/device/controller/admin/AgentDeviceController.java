package cn.iocoder.yudao.module.device.controller.admin;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.module.device.service.AgentDeviceService;
import cn.iocoder.yudao.module.device.service.DeviceRegistryService;
import cn.iocoder.yudao.module.platform.framework.PlatformTenantGuard;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.Data;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.List;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;

/**
 * 平台运营 - 代理商门户：登记设备（E4）。代理商账号是平台租户下绑定了代理商的用户（不带 store-id 头），
 * 只能操作名下品牌的门店；登记还要求代理商有实施权限。品牌由请求参数 brandTenantId 指定，门店由 storeId 指定（服务端校验归属）。
 */
@Tag(name = "平台运营 - 代理商登记设备")
@RestController
@RequestMapping("/platform/agent-portal/device")
@Validated
public class AgentDeviceController {

    @Resource
    private PlatformTenantGuard agentDeviceTenantGuard;
    @Resource
    private AgentDeviceService agentDeviceService;

    @Data
    public static class RegisterReq {
        @NotNull private Long brandTenantId;
        @NotNull private Long storeId;
        @NotNull @Valid private DeviceRegistryService.RegisterReq device;
    }

    @GetMapping("/stores")
    @Operation(summary = "名下品牌的门店列表")
    @PreAuthorize("@ss.hasPermission('platform:agent-portal:device-query')")
    public CommonResult<List<AgentDeviceService.StoreItem>> stores(@RequestParam("brandTenantId") Long brandTenantId) {
        agentDeviceTenantGuard.requirePlatform();
        return success(agentDeviceService.stores(brandTenantId));
    }

    @GetMapping("/rooms")
    @Operation(summary = "名下品牌某门店的包房（登记继电器 / 播放盒时选包房）")
    @PreAuthorize("@ss.hasPermission('platform:agent-portal:device-query')")
    public CommonResult<List<AgentDeviceService.RoomItem>> rooms(@RequestParam("brandTenantId") Long brandTenantId,
                                                                 @RequestParam("storeId") Long storeId) {
        agentDeviceTenantGuard.requirePlatform();
        return success(agentDeviceService.rooms(brandTenantId, storeId));
    }

    @GetMapping("/list")
    @Operation(summary = "名下品牌某门店的设备（基本信息与在线状态）")
    @PreAuthorize("@ss.hasPermission('platform:agent-portal:device-query')")
    public CommonResult<List<AgentDeviceService.DeviceItem>> list(@RequestParam("brandTenantId") Long brandTenantId,
                                                                  @RequestParam("storeId") Long storeId) {
        agentDeviceTenantGuard.requirePlatform();
        return success(agentDeviceService.devices(brandTenantId, storeId));
    }

    @PostMapping("/register")
    @Operation(summary = "为名下品牌的门店登记设备（返回设备密钥，只出现这一次；须有实施权限）")
    @PreAuthorize("@ss.hasPermission('platform:agent-portal:device-register')")
    public CommonResult<DeviceRegistryService.Credential> register(@Valid @RequestBody RegisterReq req) {
        agentDeviceTenantGuard.requirePlatform();
        return success(agentDeviceService.register(req.getBrandTenantId(), req.getStoreId(), req.getDevice()));
    }

}
