package cn.iocoder.yudao.module.store.service.config;

import java.util.List;
import java.util.Set;

/**
 * 配置注册表中的一项（架构方案 9.2）：配置项必须在代码里登记，未登记的键不能读写。
 *
 * @param key           键，如 trade.session.cancelGraceMinutes
 * @param type          值类型
 * @param defaultValue  平台默认值（PLATFORM 层，随代码发布）
 * @param overridableAt 允许覆盖的层级（BRAND / STORE）；空集合表示只用平台默认值
 * @param enumValues    ENUM 类型的可选值
 * @param min           INT 类型的下限（含）
 * @param max           INT 类型的上限（含）
 * @param owner         负责人（模块 / 小组）
 * @param description   说明
 */
public record ConfigDefinition(String key, ConfigType type, String defaultValue, Set<ConfigLevel> overridableAt,
                               List<String> enumValues, Long min, Long max, String owner, String description) {

    public enum ConfigType { INT, BOOL, ENUM, STRING }

    public enum ConfigLevel {
        /** 平台默认值（代码里登记的 defaultValue） */
        PLATFORM,
        BRAND,
        STORE
    }

    public ConfigDefinition {
        overridableAt = Set.copyOf(overridableAt);
        enumValues = enumValues == null ? List.of() : List.copyOf(enumValues);
        if (overridableAt.contains(ConfigLevel.PLATFORM)) {
            throw new IllegalArgumentException(key + "：PLATFORM 是默认值层，不能作为覆盖层");
        }
        // 默认值合法性由 ConfigRegistry 登记时校验（紧凑构造器里字段尚未赋值，不能调用实例方法）
    }

    public static ConfigDefinition ofInt(String key, long defaultValue, long min, long max,
                                         Set<ConfigLevel> overridableAt, String owner, String description) {
        return new ConfigDefinition(key, ConfigType.INT, String.valueOf(defaultValue), overridableAt, null, min, max,
                owner, description);
    }

    public static ConfigDefinition ofEnum(String key, Enum<?> defaultValue, Set<ConfigLevel> overridableAt,
                                          String owner, String description) {
        List<String> values = java.util.Arrays.stream(defaultValue.getDeclaringClass().getEnumConstants())
                .map(Enum::name).toList();
        return new ConfigDefinition(key, ConfigType.ENUM, defaultValue.name(), overridableAt, values, null, null,
                owner, description);
    }

    /** 校验取值；合法返回 null，否则返回原因 */
    public String validate(String value) {
        if (value == null) {
            return "值不能为空";
        }
        return switch (type) {
            case INT -> {
                long v;
                try {
                    v = Long.parseLong(value.trim());
                } catch (NumberFormatException e) {
                    yield "必须是整数";
                }
                if ((min != null && v < min) || (max != null && v > max)) {
                    yield "必须在 " + min + " 到 " + max + " 之间";
                }
                yield null;
            }
            case BOOL -> "true".equals(value) || "false".equals(value) ? null : "必须是 true 或 false";
            case ENUM -> enumValues.contains(value) ? null : "必须是 " + enumValues + " 之一";
            case STRING -> value.length() <= 512 ? null : "长度不能超过 512";
        };
    }

    /** 规范化（整数去空格） */
    public String normalize(String value) {
        return type == ConfigType.INT ? String.valueOf(Long.parseLong(value.trim())) : value;
    }

}
