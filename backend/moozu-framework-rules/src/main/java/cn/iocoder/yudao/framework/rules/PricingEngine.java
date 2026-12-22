package cn.iocoder.yudao.framework.rules;

import tools.jackson.databind.JsonNode;

import java.time.DateTimeException;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 房费计价 + 技师提成。算法与 Go 版 engine.go 逐步对应，任何改动必须两边同步并跑共享用例。
 */
public final class PricingEngine {

    private final RuleBook book;

    public PricingEngine(RuleBook book) {
        this.book = book;
    }

    /** group：并房时每个原会话一组（可空 = 同一组）。组内时段不能重叠；不同组（两间房同时使用）可以重叠 */
    private record Segment(String roomType, Instant start, Instant end, String group) {}

    private static final class Line {
        int segIndex;
        String roomType;
        LocalDate businessDate;
        String dayType;
        String band;
        Instant start;
        Instant end;
        long minutes;
        long chargedMinutes;
        long pricePerHour;
        long minCharge;
        long amount;
    }

    // ---------------------------------------------------------------- 房费

    /**
     * 并房计价口径（用户 2026-12-22 确认"各房各算再相加"）：segments 按 group 分组，第一组是主会话。
     * 赠送时长、满时折扣按各组自己的时长与房费计算（不能靠并房凑时长）；点单金额并入主会话那组一起打折；
     * 低消 = 各组低消之和，与整单折后金额比较。只有一组时与不分组完全相同。规则版本按主会话开台时间选。
     */
    public Map<String, Object> priceRoom(JsonNode in) {
        // 1. 输入校验
        ZoneId zone;
        try {
            zone = ZoneId.of(text(in, "timezone"));
        } catch (DateTimeException e) {
            throw new RuleException("INVALID_INPUT", "bad timezone");
        }
        List<Segment> segs = new ArrayList<>();
        Map<String, Instant> groupEnd = new LinkedHashMap<>();
        for (JsonNode s : in.path("segments")) {
            Instant st = instant(text(s, "start"));
            Instant en = instant(text(s, "end"));
            if (en.isBefore(st)) {
                throw new RuleException("INVALID_INPUT", "segment end before start");
            }
            String group = s.path("group").asText("");
            Instant prevEnd = groupEnd.get(group);
            if (prevEnd != null && st.isBefore(prevEnd)) {
                throw new RuleException("INVALID_INPUT", "segments overlap or not sorted");
            }
            groupEnd.put(group, en);
            segs.add(new Segment(text(s, "roomType"), st, en, group));
        }
        if (segs.isEmpty()) {
            throw new RuleException("INVALID_INPUT", "no segments");
        }
        long goods = in.path("goodsAmount").asLong(0);
        if (goods < 0) {
            throw new RuleException("INVALID_INPUT", "negative goodsAmount");
        }
        boolean isMember = in.path("member").path("isMember").asBoolean(false);
        String memberLevel = in.path("member").path("level").asText("");

        // 2. 选规则版本（按开台时间）
        RuleBook.RuleSet rs = book.select(text(in, "ruleId"), "ROOM_PRICING", pinned(in), segs.get(0).start());
        // 3. 币种
        if (!rs.currency.equals(text(in, "currency"))) {
            throw new RuleException("CURRENCY_MISMATCH", rs.currency + " vs " + text(in, "currency"));
        }

        // 4. 分段
        List<Line> lines = new ArrayList<>();
        for (int si = 0; si < segs.size(); si++) {
            Segment seg = segs.get(si);
            Instant cur = seg.start().truncatedTo(ChronoUnit.MINUTES);
            Instant end = seg.end().truncatedTo(ChronoUnit.MINUTES);
            while (cur.isBefore(end)) {
                LocalDate bd = businessDate(rs, zone, cur);
                List<Instant> bounds = bandBounds(rs, zone, bd);
                int idx = -1;
                for (int i = 0; i < rs.bands.size(); i++) {
                    if (!cur.isBefore(bounds.get(i)) && cur.isBefore(bounds.get(i + 1))) {
                        idx = i;
                        break;
                    }
                }
                if (idx < 0) {
                    throw new RuleException("INVALID_INPUT", "cannot locate time band for " + cur);
                }
                Instant next = bounds.get(idx + 1).isBefore(end) ? bounds.get(idx + 1) : end;
                String dayType = dayType(rs, bd);
                String band = rs.bands.get(idx).code();
                RuleBook.PriceRow row = rs.priceTable.stream()
                        .filter(r -> r.matches(seg.roomType(), dayType, band)).findFirst()
                        .orElseThrow(() -> new RuleException("NO_MATCHING_ROW",
                                seg.roomType() + "/" + dayType + "/" + band));
                Line l = new Line();
                l.segIndex = si;
                l.roomType = seg.roomType();
                l.businessDate = bd;
                l.dayType = dayType;
                l.band = band;
                l.start = cur;
                l.end = next;
                l.minutes = (next.getEpochSecond() - cur.getEpochSecond()) / 60;
                l.chargedMinutes = l.minutes;
                l.pricePerHour = row.pricePerHour();
                l.minCharge = row.minCharge();
                lines.add(l);
                cur = next;
            }
        }

        // 5–6. 逐组：赠送时长、金额、低消、折扣
        CelSandbox.Compiled freeExpr = rs.expression("freeMinutes", CelSandbox.ROOM_VARS);
        CelSandbox.Compiled discExpr = rs.expression("discountBps", CelSandbox.ROOM_VARS);
        long totalMinutes = 0;
        long free = 0;
        long roomFee = 0;
        long minCharge = 0;
        long subtotal = 0;
        long discounted = 0;
        long bps = 10000;
        List<Map<String, Object>> outGroups = new ArrayList<>();
        for (String group : groupEnd.keySet()) {
            boolean main = outGroups.isEmpty();
            List<Line> own = lines.stream().filter(l -> segs.get(l.segIndex).group().equals(group)).toList();
            GroupFee g = priceGroup(rs, own, main ? goods : 0, goods, isMember, memberLevel, freeExpr, discExpr);
            totalMinutes = Money.add(totalMinutes, g.minutes());
            free = Money.add(free, g.free());
            roomFee = Money.add(roomFee, g.roomFee());
            minCharge = Money.add(minCharge, g.minCharge());
            subtotal = Money.add(subtotal, g.subtotal());
            discounted = Money.add(discounted, g.discounted());
            if (main) {
                bps = g.bps();
            }
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("group", group);
            m.put("totalMinutes", g.minutes());
            m.put("freeMinutes", g.free());
            m.put("roomFee", g.roomFee());
            m.put("discountBps", g.bps());
            m.put("discountAmount", Money.sub(g.subtotal(), g.discounted()));
            m.put("minCharge", g.minCharge());
            outGroups.add(m);
        }
        long discountAmount = Money.sub(subtotal, discounted);
        long topUp = discounted < minCharge ? minCharge - discounted : 0; // 低消不打折：与折后金额比较
        long total = Money.add(discounted, topUp);

        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ruleId", rs.ruleId);
        out.put("ruleVersion", rs.version);
        out.put("currency", rs.currency);
        List<Map<String, Object>> outLines = new ArrayList<>();
        for (Line l : lines) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("roomType", l.roomType);
            m.put("businessDate", l.businessDate.toString());
            m.put("dayType", l.dayType);
            m.put("band", l.band);
            m.put("start", l.start.toString());
            m.put("end", l.end.toString());
            m.put("minutes", l.minutes);
            m.put("chargedMinutes", l.chargedMinutes);
            m.put("pricePerHour", l.pricePerHour);
            m.put("amount", l.amount);
            outLines.add(m);
        }
        out.put("lines", outLines);
        out.put("totalMinutes", totalMinutes);
        out.put("freeMinutes", free);
        out.put("roomFee", roomFee);
        out.put("goodsAmount", goods);
        out.put("subtotal", subtotal);
        out.put("discountBps", bps);
        out.put("discountAmount", discountAmount);
        out.put("minCharge", minCharge);
        out.put("minChargeTopUp", topUp);
        out.put("total", total);
        if (outGroups.size() > 1) {
            out.put("groups", outGroups); // 只在并房时输出；discountBps 为主会话那组的折扣
        }
        return out;
    }

    private record GroupFee(long minutes, long free, long roomFee, long minCharge, long subtotal, long bps, long discounted) {}

    /** 一组（一间房的一次使用，含转房各段）：ownGoods = 并入本组一起打折的点单金额，goods = 整单点单金额（表达式变量） */
    private static GroupFee priceGroup(RuleBook.RuleSet rs, List<Line> lines, long ownGoods, long goods, boolean isMember,
                                       String memberLevel, CelSandbox.Compiled freeExpr, CelSandbox.Compiled discExpr) {
        // 赠送时长（CEL），从时间轴尾部扣减
        long totalMinutes = 0;
        long grossFee = 0;
        for (Line l : lines) {
            totalMinutes = Money.add(totalMinutes, l.minutes);
            grossFee = Money.add(grossFee, Money.mulDivHalfUp(l.pricePerHour, l.minutes, 60));
        }
        Map<String, Object> act = new HashMap<>();
        act.put("totalMinutes", totalMinutes);
        act.put("isMember", isMember);
        act.put("memberLevel", memberLevel);
        act.put("goodsAmount", goods);
        act.put("roomFee", grossFee);
        long free = 0;
        if (freeExpr != null) {
            free = freeExpr.evalInt(act);
            if (free < 0) {
                throw new RuleException("INVALID_RESULT", "freeMinutes < 0");
            }
            free = Math.min(free, totalMinutes);
        }
        long remaining = free;
        for (int i = lines.size() - 1; i >= 0 && remaining > 0; i--) {
            Line l = lines.get(i);
            long take = Math.min(remaining, l.minutes);
            l.chargedMinutes = l.minutes - take;
            remaining -= take;
        }
        // 低消：MAX 取各段（时长 > 0）命中行的最大值；LAST 只看最后一个有时长的段（转房后的房型），
        // 该段内跨时段时取其中最大值
        int lastSeg = -1;
        for (Line l : lines) {
            if (l.minutes > 0) {
                lastSeg = Math.max(lastSeg, l.segIndex);
            }
        }
        boolean lastOnly = RuleBook.MIN_CHARGE_LAST.equals(rs.minChargePolicy);
        long roomFee = 0;
        long minCharge = 0;
        for (Line l : lines) {
            l.amount = Money.mulDivHalfUp(l.pricePerHour, l.chargedMinutes, 60);
            roomFee = Money.add(roomFee, l.amount);
            if (l.minutes > 0 && (!lastOnly || l.segIndex == lastSeg)) {
                minCharge = Math.max(minCharge, l.minCharge);
            }
        }
        long subtotal = Money.add(roomFee, ownGoods);
        act.put("roomFee", roomFee);
        long bps = 10000;
        if (discExpr != null) {
            bps = discExpr.evalInt(act);
            if (bps < 0 || bps > 10000) {
                throw new RuleException("INVALID_RESULT", "discountBps out of range");
            }
        }
        return new GroupFee(totalMinutes, free, roomFee, minCharge, subtotal, bps, Money.mulDivHalfUp(subtotal, bps, 10000));
    }

    /** 本地时间 → 瞬时。夏令时空档顺延（加上空档长度），重叠取较早偏移。Go 版必须实现同样语义。 */
    static Instant resolveLocal(LocalDate date, LocalTime time, ZoneId zone) {
        return ZonedDateTime.of(LocalDateTime.of(date, time), zone).toInstant();
    }

    static Instant dayStart(RuleBook.RuleSet rs, ZoneId zone, LocalDate bd) {
        return resolveLocal(bd, rs.cutover, zone);
    }

    /** 营业日 bd 满足 dayStart(bd) <= t < dayStart(bd+1)。 */
    static LocalDate businessDate(RuleBook.RuleSet rs, ZoneId zone, Instant t) {
        LocalDate d = t.atZone(zone).toLocalDate();
        if (t.isBefore(dayStart(rs, zone, d))) {
            d = d.minusDays(1);
        }
        return d;
    }

    /** 营业日内各时段起点 + 下一营业日起点（共 bands.size()+1 个）。 */
    static List<Instant> bandBounds(RuleBook.RuleSet rs, ZoneId zone, LocalDate bd) {
        List<Instant> out = new ArrayList<>();
        for (RuleBook.TimeBand b : rs.bands) {
            LocalDate d = b.start().isBefore(rs.cutover) ? bd.plusDays(1) : bd;
            out.add(resolveLocal(d, b.start(), zone));
        }
        out.add(dayStart(rs, zone, bd.plusDays(1)));
        return out;
    }

    static String dayType(RuleBook.RuleSet rs, LocalDate bd) {
        if (rs.holidays.contains(bd)) {
            return "HOLIDAY";
        }
        if (rs.makeupWorkdays.contains(bd)) {
            return "WEEKDAY";
        }
        DayOfWeek dow = bd.getDayOfWeek();
        return rs.weekendDays.contains(dow) ? "WEEKEND" : "WEEKDAY";
    }

    // ---------------------------------------------------------------- 提成

    public Map<String, Object> commission(JsonNode in) {
        Instant at = instant(text(in, "serviceAt"));
        long price = in.path("itemPrice").asLong();
        if (price < 0) {
            throw new RuleException("INVALID_INPUT", "negative itemPrice");
        }
        boolean requested = in.path("requested").asBoolean(false);
        String level = text(in, "technicianLevel");
        RuleBook.RuleSet rs = book.select(text(in, "ruleId"), "COMMISSION", pinned(in), at);
        if (!rs.currency.equals(text(in, "currency"))) {
            throw new RuleException("CURRENCY_MISMATCH", rs.currency + " vs " + text(in, "currency"));
        }
        RuleBook.LevelRow row = rs.levelTable.stream().filter(r -> r.level().equals(level)).findFirst()
                .orElseThrow(() -> new RuleException("NO_MATCHING_ROW", "level " + level));
        CelSandbox.Compiled expr = rs.expression("commission", CelSandbox.COMMISSION_VARS);
        if (expr == null) {
            throw new RuleException("COMPILE_ERROR", "missing commission expression");
        }
        Map<String, Object> act = new HashMap<>();
        act.put("itemPrice", price);
        act.put("coefficientBps", row.coefficientBps());
        act.put("requested", requested);
        act.put("technicianLevel", level);
        act.put("itemCode", in.path("itemCode").asText(""));
        long c = expr.evalInt(act);
        if (c < 0) {
            throw new RuleException("INVALID_RESULT", "commission < 0");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ruleId", rs.ruleId);
        out.put("ruleVersion", rs.version);
        out.put("currency", rs.currency);
        out.put("technicianLevel", level);
        out.put("coefficientBps", row.coefficientBps());
        out.put("itemPrice", price);
        out.put("requested", requested);
        out.put("commission", c);
        return out;
    }

    // ---------------------------------------------------------------- 积分（仅 Java）

    /**
     * 会员积分：按结账时刻选规则版本；等级系数取 levelTable（未列出的等级系数 10000），表达式 points 结果必须 >= 0。
     * 输入：ruleId、paidAt、currency、amount、svAmount、memberLevel、birthdayMonth；可选 ruleVersion。
     */
    public Map<String, Object> points(JsonNode in) {
        Instant at = instant(text(in, "paidAt"));
        long amount = in.path("amount").asLong();
        long sv = in.path("svAmount").asLong(0);
        if (amount < 0 || sv < 0 || sv > amount) {
            throw new RuleException("INVALID_INPUT", "bad amount");
        }
        String level = in.path("memberLevel").asText("");
        RuleBook.RuleSet rs = book.select(text(in, "ruleId"), "POINTS", pinned(in), at);
        if (!rs.currency.equals(text(in, "currency"))) {
            throw new RuleException("CURRENCY_MISMATCH", rs.currency + " vs " + text(in, "currency"));
        }
        long coefficient = rs.levelTable.stream().filter(r -> r.level().equals(level)).findFirst()
                .map(RuleBook.LevelRow::coefficientBps).orElse(10000L);
        CelSandbox.Compiled expr = rs.expression("points", CelSandbox.POINTS_VARS);
        if (expr == null) {
            throw new RuleException("COMPILE_ERROR", "missing points expression");
        }
        Map<String, Object> act = new HashMap<>();
        act.put("amount", amount);
        act.put("svAmount", sv);
        act.put("cashAmount", amount - sv);
        act.put("isMember", true);
        act.put("memberLevel", level);
        act.put("coefficientBps", coefficient);
        act.put("birthdayMonth", in.path("birthdayMonth").asBoolean(false));
        long p = expr.evalInt(act);
        if (p < 0) {
            throw new RuleException("INVALID_RESULT", "points < 0");
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("ruleId", rs.ruleId);
        out.put("ruleVersion", rs.version);
        out.put("currency", rs.currency);
        out.put("memberLevel", level);
        out.put("coefficientBps", coefficient);
        out.put("amount", amount);
        out.put("svAmount", sv);
        out.put("points", p);
        return out;
    }

    // ---------------------------------------------------------------- 工具

    private static Long pinned(JsonNode in) {
        return in.hasNonNull("ruleVersion") ? in.get("ruleVersion").asLong() : null;
    }

    private static String text(JsonNode n, String field) {
        JsonNode v = n.get(field);
        if (v == null || !v.isTextual()) {
            throw new RuleException("INVALID_INPUT", "missing field " + field);
        }
        return v.asText();
    }

    private static Instant instant(String s) {
        try {
            return Instant.parse(s);
        } catch (DateTimeParseException e) {
            throw new RuleException("INVALID_INPUT", "bad timestamp " + s);
        }
    }
}
