package cn.iocoder.yudao.module.device.framework;

import cn.iocoder.yudao.module.store.service.config.ConfigDefinition;
import cn.iocoder.yudao.module.store.service.config.ConfigDefinition.ConfigLevel;
import cn.iocoder.yudao.module.store.service.config.ConfigDefinitionProvider;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;

import static cn.iocoder.yudao.module.store.service.config.RuleCategories.DEVICE;

/**
 * 设备通道登记的配置项（配置注册表；规则确认单分类"设备与网关"）。
 * 离线判定（30 秒无心跳）、断网时网关本地合闸是协议 / 安全行为，留在 moozu.device.* 平台设置，不进确认单。
 */
@Component
public class DeviceConfigKeys implements ConfigDefinitionProvider {

    private static final String OWNER = "设备（moozu-module-device）";
    private static final Set<ConfigLevel> BRAND_STORE = Set.of(ConfigLevel.BRAND, ConfigLevel.STORE);

    /** 禁止升级时段开始（门店当地整点） */
    public static final String UPGRADE_BLACKOUT_START_HOUR = "device.upgrade.blackoutStartHour";
    /** 禁止升级时段结束（门店当地整点，可跨零点；与开始相同表示不设禁止时段） */
    public static final String UPGRADE_BLACKOUT_END_HOUR = "device.upgrade.blackoutEndHour";
    /** 手动通电（保洁等）保持期（分钟） */
    public static final String MANUAL_HOLD_MINUTES = "device.power.manualHoldMinutes";

    @Override
    public List<ConfigDefinition> configDefinitions() {
        return List.of(
                ConfigDefinition.ofInt(UPGRADE_BLACKOUT_START_HOUR, 18, 0, 23, BRAND_STORE, OWNER,
                                "禁止升级时段开始（门店当地时间，整点）：时段内不派发固件升级，已派发未执行的也暂缓下发")
                        .withMeta(DEVICE, "禁止升级时段开始（点）", "21"),
                ConfigDefinition.ofInt(UPGRADE_BLACKOUT_END_HOUR, 4, 0, 23, BRAND_STORE, OWNER,
                                "禁止升级时段结束（门店当地时间，整点，可跨零点，如 18 点到次日 4 点）；与开始相同表示不设禁止时段")
                        .withMeta(DEVICE, "禁止升级时段结束（点）", "21"),
                ConfigDefinition.ofInt(MANUAL_HOLD_MINUTES, 30, 1, 1440, BRAND_STORE, OWNER,
                                "手动通电（如保洁临时通电）的默认保持分钟数：保持期内对账不按包房占用改回断电；手动操作时可另填")
                        .withMeta(DEVICE, "手动通电保持期（分钟）", "22"));
    }

}
