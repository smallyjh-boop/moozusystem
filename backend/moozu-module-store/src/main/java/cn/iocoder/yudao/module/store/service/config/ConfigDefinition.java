package cn.iocoder.yudao.module.store.service.config;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
 * @param category      规则确认单的分类（中文，如"钟房与技师"）；未登记时为"其他"
 * @param name          规则确认单上的中文名；未登记时为键
 * @param decisionRef   对应 docs/PRODUCT-DECISIONS.md 的条目编号（如 "6"、"25,26"），没有为空
 * @param optionLabels  ENUM / BOOL 取值的中文含义（值 → 含义），供确认单展示
 */
public record ConfigDefinition(String key, ConfigType type, String defaultValue, Set<ConfigLevel> overridableAt,
                               List<String> enumValues, Long min, Long max, String owner, String description,
                               String category, String name, String decisionRef, Map<String, String> optionLabels) {

    /** 未归类配置项的分类 */
    public static final String CATEGORY_OTHER = "其他";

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
        category = category == null || category.isBlank() ? CATEGORY_OTHER : category;
        name = name == null || name.isBlank() ? key : name;
        decisionRef = decisionRef == null ? "" : decisionRef;
        optionLabels = optionLabels == null ? Map.of() : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(optionLabels));
        // 默认值合法性由 ConfigRegistry 登记时校验（紧凑构造器里字段尚未赋值，不能调用实例方法）
    }

    /** 兼容旧写法：不带确认单元数据（分类为"其他"、中文名为键） */
    public ConfigDefinition(String key, ConfigType type, String defaultValue, Set<ConfigLevel> overridableAt,
                            List<String> enumValues, Long min, Long max, String owner, String description) {
        this(key, type, defaultValue, overridableAt, enumValues, min, max, owner, description, null, null, null, null);
    }

    public static ConfigDefinition ofBool(String key, boolean defaultValue, Set<ConfigLevel> overridableAt,
                                          String owner, String description) {
        return new ConfigDefinition(key, ConfigType.BOOL, String.valueOf(defaultValue), overridableAt, null, null, null,
                owner, description);
    }

    /** 补上规则确认单的分类、中文名和 PRODUCT-DECISIONS 条目编号 */
    public ConfigDefinition withMeta(String category, String name, String decisionRef) {
        return new ConfigDefinition(key, type, defaultValue, overridableAt, enumValues, min, max, owner, description,
                category, name, decisionRef, optionLabels);
    }

    /** 补上取值的中文含义，按 值, 含义, 值, 含义 … 成对传入 */
    public ConfigDefinition withOptions(String... valueLabelPairs) {
        if (valueLabelPairs.length % 2 != 0) {
            throw new IllegalArgumentException(key + "：取值含义必须成对");
        }
        Map<String, String> labels = new LinkedHashMap<>();
        for (int i = 0; i < valueLabelPairs.length; i += 2) {
            labels.put(valueLabelPairs[i], valueLabelPairs[i + 1]);
        }
        return new ConfigDefinition(key, type, defaultValue, overridableAt, enumValues, min, max, owner, description,
                category, name, decisionRef, labels);
    }

    /** 取值的展示文字：有中文含义时为"含义（值）"，否则为值本身 */
    public String displayValue(String value) {
        if (value == null) {
            return null;
        }
        String label = optionLabels.get(value);
        return label == null ? value : label + "（" + value + "）";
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
