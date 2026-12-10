package cn.iocoder.yudao.module.member.service.imports;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.*;

/**
 * 老系统会员导出 CSV 的解析（RFC 4180：逗号分隔、双引号转义、允许引号内换行；UTF-8，可带 BOM）。
 * 表头支持中英文列名，列顺序不限；必填列只有手机号。
 */
public final class MemberImportCsv {

    private MemberImportCsv() {
    }

    public enum Column {
        MOBILE("手机号", "mobile", "phone"),
        COUNTRY_CODE("区号", "countryCallingCode", "countryCode"),
        NAME("姓名", "name", "nickname", "昵称"),
        LEVEL("等级", "level", "levelCode"),
        SV_PRINCIPAL("储值余额", "储值本金", "balance", "principal"),
        SV_BONUS("赠送余额", "储值赠送", "bonus"),
        CARD_TYPE("次卡卡种", "cardType", "cardTypeCode"),
        CARD_TIMES("次卡剩余次数", "次卡剩余", "cardTimes"),
        CARD_EXPIRE("次卡到期日", "cardExpire", "cardExpireDate"),
        POINTS("积分", "points");

        final List<String> names;

        Column(String... names) {
            this.names = List.of(names);
        }

        static Column of(String header) {
            String h = header.trim();
            for (Column c : values()) {
                for (String n : c.names) {
                    if (n.equalsIgnoreCase(h)) {
                        return c;
                    }
                }
            }
            return null;
        }
    }

    /** 一个数据行：行号（表头为第 1 行）+ 列值 */
    public record Row(int rowNo, Map<Column, String> values) {
        public String get(Column c) {
            String v = values.get(c);
            return v == null ? "" : v.trim();
        }
    }

    public record Parsed(List<Row> rows, List<String> unknownHeaders) {
    }

    public static Parsed parse(byte[] content, int maxRows) {
        String text = new String(content, StandardCharsets.UTF_8);
        if (text.startsWith("﻿")) {
            text = text.substring(1);
        }
        List<List<String>> records = records(text);
        if (records.isEmpty()) {
            throw new IllegalArgumentException("文件为空");
        }
        List<String> header = records.get(0);
        Map<Integer, Column> mapping = new HashMap<>();
        List<String> unknown = new ArrayList<>();
        for (int i = 0; i < header.size(); i++) {
            Column c = Column.of(header.get(i));
            if (c == null) {
                if (!header.get(i).isBlank()) {
                    unknown.add(header.get(i).trim());
                }
                continue;
            }
            if (mapping.containsValue(c)) {
                throw new IllegalArgumentException("表头列重复：" + header.get(i));
            }
            mapping.put(i, c);
        }
        if (!mapping.containsValue(Column.MOBILE)) {
            throw new IllegalArgumentException("缺少手机号列（表头：手机号 / mobile）");
        }
        List<Row> rows = new ArrayList<>();
        for (int r = 1; r < records.size(); r++) {
            List<String> rec = records.get(r);
            if (rec.stream().allMatch(String::isBlank)) {
                continue;
            }
            if (rows.size() >= maxRows) {
                throw new TooManyRowsException(maxRows);
            }
            Map<Column, String> values = new EnumMap<>(Column.class);
            for (Map.Entry<Integer, Column> e : mapping.entrySet()) {
                values.put(e.getValue(), e.getKey() < rec.size() ? rec.get(e.getKey()) : "");
            }
            rows.add(new Row(r + 1, values));
        }
        return new Parsed(rows, unknown);
    }

    public static final class TooManyRowsException extends RuntimeException {
        public final int max;

        TooManyRowsException(int max) {
            super("too many rows");
            this.max = max;
        }
    }

    /** 金额（元等主单位，最多到币种的小数位）→ 最小货币单位；空为 0 */
    public static long amount(String text, String currency) {
        if (text.isEmpty()) {
            return 0;
        }
        BigDecimal v;
        try {
            v = new BigDecimal(text.replace(",", ""));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("金额格式不正确：" + text);
        }
        int digits = Math.max(0, Currency.getInstance(currency).getDefaultFractionDigits());
        if (v.signum() < 0) {
            throw new IllegalArgumentException("金额不能为负：" + text);
        }
        if (v.stripTrailingZeros().scale() > digits) {
            throw new IllegalArgumentException("金额小数位超过 " + digits + " 位：" + text);
        }
        try {
            return v.movePointRight(digits).longValueExact();
        } catch (ArithmeticException e) {
            throw new IllegalArgumentException("金额过大：" + text);
        }
    }

    public static Integer positiveInt(String text, String label) {
        if (text.isEmpty()) {
            return null;
        }
        try {
            int v = Integer.parseInt(text);
            if (v <= 0 || v > 100_000) {
                throw new IllegalArgumentException(label + "必须在 1–100000：" + text);
            }
            return v;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(label + "必须是整数：" + text);
        }
    }

    public static long nonNegativeLong(String text, String label) {
        if (text.isEmpty()) {
            return 0;
        }
        try {
            long v = Long.parseLong(text);
            if (v < 0 || v > 1_000_000_000L) {
                throw new IllegalArgumentException(label + "必须在 0–1000000000：" + text);
            }
            return v;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(label + "必须是整数：" + text);
        }
    }

    public static LocalDate date(String text) {
        if (text.isEmpty()) {
            return null;
        }
        try {
            return LocalDate.parse(text.replace('/', '-'));
        } catch (DateTimeParseException e) {
            throw new IllegalArgumentException("日期格式应为 yyyy-MM-dd：" + text);
        }
    }

    private static List<List<String>> records(String text) {
        List<List<String>> out = new ArrayList<>();
        List<String> cur = new ArrayList<>();
        StringBuilder field = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (quoted) {
                if (ch == '"') {
                    if (i + 1 < text.length() && text.charAt(i + 1) == '"') {
                        field.append('"');
                        i++;
                    } else {
                        quoted = false;
                    }
                } else {
                    field.append(ch);
                }
            } else if (ch == '"') {
                quoted = true;
            } else if (ch == ',') {
                cur.add(field.toString());
                field.setLength(0);
            } else if (ch == '\n' || ch == '\r') {
                if (ch == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') {
                    i++;
                }
                cur.add(field.toString());
                field.setLength(0);
                out.add(cur);
                cur = new ArrayList<>();
            } else {
                field.append(ch);
            }
        }
        if (quoted) {
            throw new IllegalArgumentException("引号未闭合");
        }
        if (field.length() > 0 || !cur.isEmpty()) {
            cur.add(field.toString());
            out.add(cur);
        }
        return out;
    }

}
