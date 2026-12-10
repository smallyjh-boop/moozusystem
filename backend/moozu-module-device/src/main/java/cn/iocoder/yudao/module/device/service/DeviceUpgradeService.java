package cn.iocoder.yudao.module.device.service;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.module.device.dal.dataobject.DeviceDO;
import cn.iocoder.yudao.module.device.dal.dataobject.DeviceUpgradeBatchDO;
import cn.iocoder.yudao.module.device.dal.dataobject.DeviceUpgradeTaskDO;
import cn.iocoder.yudao.module.device.dal.mysql.DeviceMapper;
import cn.iocoder.yudao.module.device.dal.mysql.DeviceUpgradeBatchMapper;
import cn.iocoder.yudao.module.device.dal.mysql.DeviceUpgradeTaskMapper;
import cn.iocoder.yudao.module.device.enums.DeviceType;
import cn.iocoder.yudao.module.device.framework.DeviceProperties;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import jakarta.annotation.Resource;
import lombok.Data;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.*;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.device.enums.DeviceErrorCodes.*;

/**
 * 设备远程升级：品牌级批次（版本、升级包、灰度比例）→ 按门店派发（写设备影子的 firmware 期望）→ 设备上报版本即完成。
 *
 * 晚高峰（门店当地时间，默认 18:00–04:00）禁止派发；已派发但设备还没执行的，晚高峰期间通道不下发 firmware 键（见 ShadowLogic.deliverable）。
 */
@Service
public class DeviceUpgradeService {

    @Resource
    private DeviceUpgradeBatchMapper batchMapper;
    @Resource
    private DeviceUpgradeTaskMapper taskMapper;
    @Resource
    private DeviceMapper deviceMapper;
    @Resource
    private DeviceShadowService shadowService;
    @Resource
    private DeviceStoreClock clock;
    @Resource
    private DeviceProperties deviceProperties;

    @Data
    public static class BatchCreateReq {
        private String deviceType;
        private String targetVersion;
        private String packageUrl;
        private String packageSha256;
        private Integer grayPercent;
        private String note;
    }

    /** 创建批次（品牌级） */
    public DeviceUpgradeBatchDO createBatch(BatchCreateReq req) {
        if (DeviceType.parse(req.getDeviceType()) == null) {
            throw exception(UPGRADE_BATCH_INVALID, "设备类型");
        }
        if (StrUtil.isBlank(req.getTargetVersion()) || req.getTargetVersion().length() > 32) {
            throw exception(UPGRADE_BATCH_INVALID, "目标版本");
        }
        if (StrUtil.isBlank(req.getPackageUrl()) || req.getPackageUrl().length() > 512) {
            throw exception(UPGRADE_BATCH_INVALID, "升级包地址");
        }
        if (req.getPackageSha256() == null || !req.getPackageSha256().matches("[0-9a-fA-F]{64}")) {
            throw exception(UPGRADE_BATCH_INVALID, "升级包 SHA-256");
        }
        if (req.getGrayPercent() == null || req.getGrayPercent() < 1 || req.getGrayPercent() > 100) {
            throw exception(UPGRADE_BATCH_INVALID, "灰度比例 1–100");
        }
        DeviceUpgradeBatchDO b = new DeviceUpgradeBatchDO();
        b.setDeviceType(req.getDeviceType());
        b.setTargetVersion(req.getTargetVersion());
        b.setPackageUrl(req.getPackageUrl());
        b.setPackageSha256(req.getPackageSha256().toLowerCase());
        b.setGrayPercent(req.getGrayPercent());
        b.setStatus(DeviceUpgradeBatchDO.STATUS_ACTIVE);
        b.setNote(StrUtil.maxLength(req.getNote(), 250));
        batchMapper.insert(b);
        return b;
    }

    public List<DeviceUpgradeBatchDO> listBatches() {
        return batchMapper.selectListLatest();
    }

    /** 调整灰度比例 / 暂停（品牌级）；扩大比例后再派发，已入选的设备不变 */
    public DeviceUpgradeBatchDO updateBatch(Long id, Integer grayPercent, String status) {
        DeviceUpgradeBatchDO b = validateBatch(id);
        if (grayPercent != null) {
            if (grayPercent < 1 || grayPercent > 100) {
                throw exception(UPGRADE_BATCH_INVALID, "灰度比例 1–100");
            }
            b.setGrayPercent(grayPercent);
        }
        if (status != null) {
            if (!DeviceUpgradeBatchDO.STATUS_ACTIVE.equals(status) && !DeviceUpgradeBatchDO.STATUS_PAUSED.equals(status)) {
                throw exception(UPGRADE_BATCH_INVALID, "状态");
            }
            b.setStatus(status);
        }
        batchMapper.updateById(b);
        return b;
    }

    /** 派发结果 */
    public record DispatchResult(Long batchId, Long storeId, String storeLocalTime, int candidates, int selected,
                                 int dispatched, int alreadyAtTarget, List<String> dispatchedDevices) {
    }

    /** 向当前门店派发（门店级）。晚高峰拒绝 */
    public DispatchResult dispatch(Long batchId) {
        DeviceUpgradeBatchDO b = validateBatch(batchId);
        if (!DeviceUpgradeBatchDO.STATUS_ACTIVE.equals(b.getStatus())) {
            throw exception(UPGRADE_BATCH_PAUSED);
        }
        Long storeId = StoreContextHolder.getRequiredStoreId();
        StoreDO store = clock.store(storeId);
        String local = clock.localTime(store).withNano(0).toString();
        if (clock.inUpgradeBlackout(store)) {
            throw exception(UPGRADE_PEAK_HOURS, local, deviceProperties.getUpgradeBlackoutStart(),
                    deviceProperties.getUpgradeBlackoutEnd());
        }
        List<DeviceDO> candidates = deviceMapper.selectActiveByType(b.getDeviceType());
        LocalDateTime now = clock.nowUtc();
        int selected = 0;
        int atTarget = 0;
        List<String> dispatched = new ArrayList<>();
        for (DeviceDO d : candidates) {
            if (!ShadowLogic.grayPicked(d.getDeviceCode(), b.getGrayPercent())) {
                continue;
            }
            selected++;
            if (b.getTargetVersion().equals(d.getFirmwareVersion())) {
                atTarget++;
                continue;
            }
            if (taskMapper.selectByBatchAndDevice(b.getId(), d.getId()) != null) {
                continue; // 已派发过（重复派发幂等）
            }
            DeviceUpgradeTaskDO t = new DeviceUpgradeTaskDO();
            t.setBatchId(b.getId());
            t.setDeviceId(d.getId());
            t.setFromVersion(d.getFirmwareVersion());
            t.setTargetVersion(b.getTargetVersion());
            t.setStatus(DeviceUpgradeTaskDO.STATUS_DISPATCHED);
            t.setDispatchedAtUtc(now);
            try {
                taskMapper.insert(t);
            } catch (DuplicateKeyException e) {
                continue;
            }
            taskMapper.supersede(d.getId(), b.getId(), now);
            Map<String, Object> firmware = new LinkedHashMap<>();
            firmware.put("version", b.getTargetVersion());
            firmware.put("url", b.getPackageUrl());
            firmware.put("sha256", b.getPackageSha256());
            firmware.put("batchId", String.valueOf(b.getId()));
            shadowService.setDesired(d, Map.of(ShadowLogic.KEY_FIRMWARE, firmware));
            dispatched.add(d.getDeviceCode());
        }
        return new DispatchResult(b.getId(), storeId, local, candidates.size(), selected, dispatched.size(), atTarget,
                dispatched);
    }

    public List<DeviceUpgradeTaskDO> listTasks(Long batchId) {
        return taskMapper.selectListByBatch(batchId);
    }

    /** 设备上报固件版本：更新设备记录，完成目标为该版本的任务 */
    public void onFirmwareReported(DeviceDO device, String version) {
        if (StrUtil.isBlank(version) || version.length() > 32) {
            return;
        }
        deviceMapper.updateFirmware(device.getId(), version);
        taskMapper.markSuccess(device.getId(), version, clock.nowUtc());
    }

    private DeviceUpgradeBatchDO validateBatch(Long id) {
        DeviceUpgradeBatchDO b = batchMapper.selectById(id);
        if (b == null) {
            throw exception(UPGRADE_BATCH_NOT_EXISTS);
        }
        return b;
    }

}
