package cn.iocoder.yudao.module.store.service.map;

import cn.iocoder.yudao.module.store.service.config.ConfigDefinition;
import cn.iocoder.yudao.module.store.service.config.ConfigDefinition.ConfigLevel;
import cn.iocoder.yudao.module.store.service.config.ConfigDefinitionProvider;
import cn.iocoder.yudao.module.store.service.config.RuleCategories;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;

/** 房态登记的配置项（配置注册表，架构方案 9.2） */
@Component
public class RoomStatusConfigKeys implements ConfigDefinitionProvider {

    /** 开台超过该分钟数仍未结账：叠加"超时未结"标记 */
    public static final String OVERTIME_MINUTES = "store.roomStatus.overtimeMinutes";
    /** 开始结账超过该分钟数仍未收齐：叠加"结账超时"标记 */
    public static final String SETTLE_STALE_MINUTES = "store.roomStatus.settleStaleMinutes";

    @Override
    public List<ConfigDefinition> configDefinitions() {
        return List.of(
                ConfigDefinition.ofInt(OVERTIME_MINUTES, 360, 10, 2880, Set.of(ConfigLevel.BRAND, ConfigLevel.STORE),
                        "门店（moozu-module-store）",
                        "房态：开台超过该分钟数仍未结账，叠加\"超时未结\"标记")
                        .withMeta(RuleCategories.ROOM_STATUS, "超时未结提醒（分钟）", ""),
                ConfigDefinition.ofInt(SETTLE_STALE_MINUTES, 15, 1, 1440, Set.of(ConfigLevel.BRAND, ConfigLevel.STORE),
                        "门店（moozu-module-store）",
                        "房态：开始结账超过该分钟数仍未收齐，叠加\"结账超时\"标记")
                        .withMeta(RuleCategories.ROOM_STATUS, "结账超时提醒（分钟）", ""));
    }

}
