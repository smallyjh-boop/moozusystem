package cn.iocoder.yudao.module.device.controller.admin;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.store.core.aop.StoreRequired;
import cn.iocoder.yudao.module.device.dal.dataobject.DeviceDO;
import cn.iocoder.yudao.module.device.dal.dataobject.DevicePowerIntervalDO;
import cn.iocoder.yudao.module.device.dal.dataobject.DeviceUpgradeTaskDO;
import cn.iocoder.yudao.module.device.service.*;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.module.device.enums.DeviceErrorCodes.SHADOW_DESIRED_INVALID;

/**
 * 门店设备管理（门店级，需 tenant-id、store-id 请求头）：注册 / 吊销 / 轮换密钥、在线状态、影子、通电记录、升级派发。
 */
@Tag(name = "管理后台 - 门店设备")
@RestController
@RequestMapping("/device")
@Validated
@StoreRequired
public class MoozuDeviceController {

    @Resource
    private DeviceRegistryService registryService;
    @Resource
    private DeviceStoreClock deviceStoreClock;
    @Resource
    private DeviceShadowService shadowService;
    @Resource
    private DeviceReconcileService deviceReconcileService;
    @Resource
    private DevicePowerService powerService;
    @Resource
    private DeviceUpgradeService upgradeService;
    @Resource
    private DeviceUplinkService uplinkService;

    @PostMapping("/register")
    @Operation(summary = "注册设备（返回设备密钥，只出现这一次）")
    @PreAuthorize("@ss.hasPermission('device:device:create')")
    public CommonResult<DeviceRegistryService.Credential> register(@RequestBody DeviceRegistryService.RegisterReq req) {
        return success(registryService.register(req));
    }

    @Data
    public static class RevokeReq {
        @NotNull private Long id;
        @Size(max = 250) private String reason;
    }

    @PostMapping("/revoke")
    @Operation(summary = "吊销设备（不可恢复，之后该设备一切请求被拒）")
    @PreAuthorize("@ss.hasPermission('device:device:revoke')")
    public CommonResult<DeviceDO> revoke(@Valid @RequestBody RevokeReq req) {
        return success(registryService.revoke(req.getId(), req.getReason()));
    }

    @PostMapping("/rotate-key")
    @Operation(summary = "轮换设备密钥（旧密钥立即失效，返回新密钥）")
    @PreAuthorize("@ss.hasPermission('device:device:revoke')")
    public CommonResult<DeviceRegistryService.Credential> rotateKey(@RequestParam("id") Long id) {
        return success(registryService.rotateKey(id));
    }

    @GetMapping("/list")
    @Operation(summary = "本店设备列表（含在线状态、影子）——房态、看板用")
    @PreAuthorize("@ss.hasPermission('device:device:query')")
    public CommonResult<List<DeviceRegistryService.DeviceView>> list(
            @RequestParam(value = "deviceType", required = false) String deviceType,
            @RequestParam(value = "roomId", required = false) Long roomId) {
        return success(registryService.list(deviceType, roomId));
    }

    @GetMapping("/get")
    @Operation(summary = "设备详情（含影子）")
    @PreAuthorize("@ss.hasPermission('device:device:query')")
    public CommonResult<DeviceRegistryService.DeviceView> get(@RequestParam("id") Long id) {
        return success(registryService.view(id));
    }

    @GetMapping("/summary")
    @Operation(summary = "本店设备在线汇总")
    @PreAuthorize("@ss.hasPermission('device:device:query')")
    public CommonResult<DeviceRegistryService.StoreOnlineSummary> summary() {
        return success(registryService.summary());
    }

    @Data
    public static class SetDesiredReq {
        @NotNull private Long id;
        @NotEmpty private Map<String, Object> desired;
        /** 手动保持分钟数（期间对账不按包房占用修正通电状态），不填用门店配置 device.power.manualHoldMinutes（默认 30） */
        private Integer holdMinutes;
    }

    @PostMapping("/shadow/set-desired")
    @Operation(summary = "手动设置期望状态（如保洁临时通电）；继电器的手动通电在保持期内不被对账修正")
    @PreAuthorize("@ss.hasPermission('device:shadow:update')")
    public CommonResult<DeviceShadowService.DesiredResult> setDesired(@Valid @RequestBody SetDesiredReq req) {
        DeviceDO device = registryService.validateExists(req.getId());
        Map<String, Object> patch = new LinkedHashMap<>(req.getDesired());
        if (patch.keySet().stream().anyMatch(k -> k.startsWith("_") || k.length() > 64)) {
            throw exception(SHADOW_DESIRED_INVALID, "键不能以下划线开头且不超过 64 字符");
        }
        if (patch.containsKey(ShadowLogic.KEY_POWER)) {
            int hold = DeviceStoreClock.holdMinutes(req.getHoldMinutes(), deviceStoreClock.manualHoldMinutes());
            patch.put(ShadowLogic.KEY_MANUAL_UNTIL, System.currentTimeMillis() + hold * 60_000L);
        }
        return success(shadowService.setDesired(device, patch));
    }

    @PostMapping("/reconcile")
    @Operation(summary = "立即对账本店（全量修正继电器期望 + 重发不一致的影子）")
    @PreAuthorize("@ss.hasPermission('device:shadow:update')")
    public CommonResult<DeviceReconcileService.ReconcileResult> reconcile() {
        return success(deviceReconcileService.reconcileStore());
    }

    @Data
    public static class SendEventReq {
        @NotNull private Long id;
        @NotBlank @Size(max = 64) private String msgId;
        @NotBlank @Size(max = 64) private String type;
        private Object payload;
    }

    @PostMapping("/event/send")
    @Operation(summary = "向设备下发事件（QoS 0；运维 / 联调用，业务模块直接调用 DeviceUplinkService.sendEvent）")
    @PreAuthorize("@ss.hasPermission('device:shadow:update')")
    public CommonResult<Boolean> sendEvent(@Valid @RequestBody SendEventReq req) {
        uplinkService.sendEvent(registryService.validateExists(req.getId()), req.getMsgId(), req.getType(),
                req.getPayload());
        return success(true);
    }

    @GetMapping("/power/intervals")
    @Operation(summary = "按营业日查包房通电区间（防飞单）")
    @PreAuthorize("@ss.hasPermission('device:power:query')")
    public CommonResult<List<DevicePowerIntervalDO>> intervals(
            @RequestParam("businessDate") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate businessDate,
            @RequestParam(value = "roomId", required = false) Long roomId) {
        return success(powerService.listByDate(businessDate, roomId));
    }

    @GetMapping("/power/session-check")
    @Operation(summary = "开台时长 vs 通电时长核对（含会话前后 1 小时的可疑通电）")
    @PreAuthorize("@ss.hasPermission('device:power:query')")
    public CommonResult<DevicePowerService.SessionPowerCheck> sessionCheck(@RequestParam("sessionId") Long sessionId) {
        return success(powerService.checkSession(sessionId));
    }

    @PostMapping("/upgrade/dispatch")
    @Operation(summary = "向本店派发升级批次（按灰度比例选设备；门店当地晚高峰拒绝）")
    @PreAuthorize("@ss.hasPermission('device:upgrade:dispatch')")
    public CommonResult<DeviceUpgradeService.DispatchResult> dispatch(@RequestParam("batchId") Long batchId) {
        return success(upgradeService.dispatch(batchId));
    }

    @GetMapping("/upgrade/tasks")
    @Operation(summary = "本店某批次的升级任务")
    @PreAuthorize("@ss.hasPermission('device:upgrade:query')")
    public CommonResult<List<DeviceUpgradeTaskDO>> tasks(@RequestParam("batchId") Long batchId) {
        return success(upgradeService.listTasks(batchId));
    }

}
