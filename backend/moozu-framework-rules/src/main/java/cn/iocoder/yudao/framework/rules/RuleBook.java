package cn.iocoder.yudao.framework.rules;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Path;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** 规则库：从 JSON 加载多个规则集（同一 ruleId 可有多个版本），按生效时间选版本。 */
public final class RuleBook {

    public static final String MIN_CHARGE_MAX = "MAX";
    public static final String MIN_CHARGE_LAST = "LAST";

    public record TimeBand(String code, LocalTime start) {}

    public record PriceRow(String roomType, String dayType, String band, long pricePerHour, long minCharge) {
        boolean matches(String rt, String dt, String b) {
            return (roomType.equals("*") || roomType.equals(rt))
                    && (dayType.equals("*") || dayType.equals(dt))
                    && (band.equals("*") || band.equals(b));
        }
    }

    public record LevelRow(String level, long coefficientBps) {}

    public static final class RuleSet {
        public final String ruleId;
        public final long version;
        public final Instant effectiveFrom;
        public final String kind;
        public final String currency;
        public final LocalTime cutover;
        /** 按"距营业日切换点的偏移"排序，第一个必须从切换点开始。 */
        public final List<TimeBand> bands;
        public final Set<DayOfWeek> weekendDays;
        public final Set<LocalDate> holidays;
        public final Set<LocalDate> makeupWorkdays;
        public final List<PriceRow> priceTable;
        public final List<LevelRow> levelTable;
        public final Map<String, String> expressions;
        /** 转房低消策略：MAX（默认，取各段命中行低消的最大值）/ LAST（按最后一段房型命中行的低消） */
        public final String minChargePolicy;
        private final Map<String, CelSandbox.Compiled> compiled = new ConcurrentHashMap<>();

        RuleSet(JsonNode n) {
            ruleId = n.path("ruleId").asText();
            version = n.path("version").asLong();
            effectiveFrom = OffsetDateTime.parse(n.path("effectiveFrom").asText()).toInstant();
            kind = n.path("kind").asText();
            currency = n.path("currency").asText();
            cutover = n.hasNonNull("businessDayCutover") ? LocalTime.parse(n.get("businessDayCutover").asText()) : null;
            List<TimeBand> bs = new ArrayList<>();
            for (JsonNode b : n.path("timeBands")) {
                bs.add(new TimeBand(b.path("code").asText(), LocalTime.parse(b.path("start").asText())));
            }
            if (cutover != null) {
                bs.sort(Comparator.comparingLong(b -> offsetFromCutover(b.start())));
                if (bs.isEmpty() || !bs.get(0).start().equals(cutover)) {
                    throw new IllegalArgumentException(ruleId + " v" + version + ": first time band must start at cutover");
                }
            }
            bands = List.copyOf(bs);
            JsonNode cal = n.path("calendar");
            Set<DayOfWeek> wd = new HashSet<>();
            for (JsonNode d : cal.path("weekendDays")) {
                wd.add(dow(d.asText()));
            }
            weekendDays = Set.copyOf(wd);
            holidays = dates(cal.path("holidays"));
            makeupWorkdays = dates(cal.path("makeupWorkdays"));
            List<PriceRow> rows = new ArrayList<>();
            for (JsonNode r : n.path("priceTable")) {
                rows.add(new PriceRow(r.path("roomType").asText(), r.path("dayType").asText(), r.path("band").asText(),
                        r.path("pricePerHour").asLong(), r.path("minCharge").asLong()));
            }
            priceTable = List.copyOf(rows);
            List<LevelRow> levels = new ArrayList<>();
            for (JsonNode r : n.path("levelTable")) {
                levels.add(new LevelRow(r.path("level").asText(), r.path("coefficientBps").asLong()));
            }
            levelTable = List.copyOf(levels);
            Map<String, String> ex = new LinkedHashMap<>();
            n.path("expressions").properties().forEach(e -> ex.put(e.getKey(), e.getValue().asText()));
            expressions = Map.copyOf(ex);
            minChargePolicy = n.hasNonNull("minChargePolicy") ? n.get("minChargePolicy").asText() : MIN_CHARGE_MAX;
            if (!MIN_CHARGE_MAX.equals(minChargePolicy) && !MIN_CHARGE_LAST.equals(minChargePolicy)) {
                throw new IllegalArgumentException(ruleId + " v" + version + ": bad minChargePolicy " + minChargePolicy);
            }
        }

        long offsetFromCutover(LocalTime t) {
            long d = Duration.between(cutover, t).toMinutes();
            return d < 0 ? d + 24 * 60 : d;
        }

        /** 懒编译：规则发布时应全量预编译校验，这里为了让恶意规则用例在执行期报错而延迟。 */
        public CelSandbox.Compiled expression(String name, Map<String, dev.cel.common.types.CelType> vars) {
            String src = expressions.get(name);
            if (src == null) {
                return null;
            }
            return compiled.computeIfAbsent(name, k -> CelSandbox.compile(src, vars));
        }

        private static Set<LocalDate> dates(JsonNode arr) {
            Set<LocalDate> s = new HashSet<>();
            for (JsonNode d : arr) {
                s.add(LocalDate.parse(d.asText()));
            }
            return Set.copyOf(s);
        }

        private static DayOfWeek dow(String s) {
            return switch (s) {
                case "MON" -> DayOfWeek.MONDAY;
                case "TUE" -> DayOfWeek.TUESDAY;
                case "WED" -> DayOfWeek.WEDNESDAY;
                case "THU" -> DayOfWeek.THURSDAY;
                case "FRI" -> DayOfWeek.FRIDAY;
                case "SAT" -> DayOfWeek.SATURDAY;
                case "SUN" -> DayOfWeek.SUNDAY;
                default -> throw new IllegalArgumentException("bad weekday " + s);
            };
        }
    }

    private final List<RuleSet> ruleSets;

    private RuleBook(List<RuleSet> ruleSets) {
        this.ruleSets = ruleSets;
    }

    /** 由若干个规则版本（每个是一份完整的 ruleSet JSON）组成规则库 */
    public static RuleBook of(List<JsonNode> ruleSetNodes) {
        List<RuleSet> sets = new ArrayList<>();
        for (JsonNode n : ruleSetNodes) {
            sets.add(new RuleSet(n));
        }
        return new RuleBook(List.copyOf(sets));
    }

    /**
     * 发布前校验：能解析、kind 合法、全部表达式在沙箱内预编译通过。返回解析后的规则版本。
     */
    public static RuleSet validateForPublish(JsonNode ruleSetNode) {
        RuleSet rs;
        try {
            rs = new RuleSet(ruleSetNode);
        } catch (RuleException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new RuleException("INVALID_RULE", "规则格式不正确：" + e.getMessage(), e);
        }
        Map<String, dev.cel.common.types.CelType> vars = switch (rs.kind) {
            case "ROOM_PRICING" -> CelSandbox.ROOM_VARS;
            case "COMMISSION" -> CelSandbox.COMMISSION_VARS;
            case "POINTS" -> CelSandbox.POINTS_VARS;
            default -> throw new RuleException("INVALID_RULE", "未知规则类型：" + rs.kind);
        };
        for (String name : rs.expressions.keySet()) {
            rs.expression(name, vars);
        }
        return rs;
    }

    public static RuleBook load(Path path) throws IOException {
        JsonNode root = new ObjectMapper().readTree(path.toFile());
        List<RuleSet> sets = new ArrayList<>();
        for (JsonNode n : root.path("ruleSets")) {
            sets.add(new RuleSet(n));
        }
        return new RuleBook(List.copyOf(sets));
    }

    /**
     * 选版本：指定了版本号则精确匹配（复算/争议处理）；否则取 effectiveFrom <= at 中最晚生效的版本。
     * at 是"开台时间 / 服务开始时间"，保证旧单整单使用旧版本。
     */
    public RuleSet select(String ruleId, String kind, Long pinnedVersion, Instant at) {
        RuleSet best = null;
        for (RuleSet rs : ruleSets) {
            if (!rs.ruleId.equals(ruleId) || !rs.kind.equals(kind)) {
                continue;
            }
            if (pinnedVersion != null) {
                if (rs.version == pinnedVersion) {
                    return rs;
                }
                continue;
            }
            if (rs.effectiveFrom.isAfter(at)) {
                continue;
            }
            if (best == null || rs.effectiveFrom.isAfter(best.effectiveFrom)
                    || (rs.effectiveFrom.equals(best.effectiveFrom) && rs.version > best.version)) {
                best = rs;
            }
        }
        if (best == null) {
            throw new RuleException("RULE_NOT_FOUND", "no rule set " + ruleId + " for " + at
                    + (pinnedVersion != null ? " version " + pinnedVersion : ""));
        }
        return best;
    }
}
