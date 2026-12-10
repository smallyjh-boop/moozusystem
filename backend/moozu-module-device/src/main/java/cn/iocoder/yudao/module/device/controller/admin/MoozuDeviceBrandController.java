package cn.iocoder.yudao.module.device.controller.admin;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.store.core.web.StoreAccessChecker;
import cn.iocoder.yudao.module.device.dal.dataobject.DeviceUpgradeBatchDO;
import cn.iocoder.yudao.module.device.service.DeviceRegistryService;
import cn.iocoder.yudao.module.device.service.DeviceUpgradeService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.TreeSet;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;

/**
 * 品牌级设备接口（不带 store-id）：升级批次、多门店在线看板。
 */
@Tag(name = "管理后台 - 门店设备（品牌级）")
@RestController
@RequestMapping("/device/brand")
@Validated
public class MoozuDeviceBrandController {

    @Resource
    private DeviceUpgradeService upgradeService;
    @Resource
    private DeviceRegistryService registryService;
    @Resource
    private StoreAccessChecker storeAccessChecker;

    @PostMapping("/upgrade/batch/create")
    @Operation(summary = "创建升级批次（目标版本、升级包、灰度比例）")
    @PreAuthorize("@ss.hasPermission('device:upgrade:create')")
    public CommonResult<DeviceUpgradeBatchDO> createBatch(@RequestBody DeviceUpgradeService.BatchCreateReq req) {
        return success(upgradeService.createBatch(req));
    }

    @PostMapping("/upgrade/batch/update")
    @Operation(summary = "调整灰度比例 / 暂停恢复（ACTIVE / PAUSED）")
    @PreAuthorize("@ss.hasPermission('device:upgrade:create')")
    public CommonResult<DeviceUpgradeBatchDO> updateBatch(@RequestParam("id") Long id,
                                                          @RequestParam(value = "grayPercent", required = false) Integer grayPercent,
                                                          @RequestParam(value = "status", required = false) String status) {
        return success(upgradeService.updateBatch(id, grayPercent, status));
    }

    @GetMapping("/upgrade/batch/list")
    @Operation(summary = "升级批次列表")
    @PreAuthorize("@ss.hasPermission('device:upgrade:query')")
    public CommonResult<List<DeviceUpgradeBatchDO>> listBatches() {
        return success(upgradeService.listBatches());
    }

    @GetMapping("/online-summary")
    @Operation(summary = "我可访问的各门店设备在线汇总（平台 / 品牌看板）")
    @PreAuthorize("@ss.hasPermission('device:device:query')")
    public CommonResult<List<DeviceRegistryService.StoreOnlineSummary>> onlineSummary() {
        return success(registryService.summaries(new TreeSet<>(storeAccessChecker.getAccessibleStoreIds(getLoginUserId()))));
    }

}
