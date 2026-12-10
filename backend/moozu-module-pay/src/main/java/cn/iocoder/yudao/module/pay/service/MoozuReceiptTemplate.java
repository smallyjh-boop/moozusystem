package cn.iocoder.yudao.module.pay.service;

import java.math.BigDecimal;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 简单文本小票模板：
 * <ul>
 *     <li>{@code ${变量}} 替换为单值；未知变量保存模板时报错</li>
 *     <li>整行只有一个列表变量（{@code ${items}} / {@code ${payments}} / {@code ${refunds}} / {@code ${methods}}）时，
 *     展开为多行（左边名称、右边金额，按打印宽度对齐）</li>
 *     <li>{@code ${line}} 整行分隔线</li>
 * </ul>
 * 宽度按半角计（58mm 纸 32 列），中日韩、泰文全角字符按 2 列。
 */
public final class MoozuReceiptTemplate {

    private MoozuReceiptTemplate() {
    }

    public static final int WIDTH = 32;
    public static final Set<String> TYPES = Set.of("SETTLE_BILL", "RECEIPT", "SHIFT");
    public static final Set<String> LIST_VARS = Set.of("items", "payments", "refunds", "methods");
    public static final Set<String> SCALAR_VARS = Set.of("storeName", "title", "billNo", "roomNo", "businessDate",
            "amountDue", "paidAmount", "refundedAmount", "netAmount", "currency", "printTime", "cashier", "openedAt",
            "closedAt", "openingFloat", "expectedCash", "countedCash", "cashDiff", "diffReason", "line");
    private static final Pattern VAR = Pattern.compile("\\$\\{([a-zA-Z]+)}");

    /** 一行"名称 ... 金额" */
    public record Row(String left, String right) {
    }

    public static String defaultTemplate(String type) {
        return switch (type) {
            case "SETTLE_BILL" -> String.join("\n", "${storeName}", "结账单", "单号：${billNo}", "包房：${roomNo}",
                    "营业日：${businessDate}", "${line}", "${items}", "${line}", "应收：${amountDue}", "${payments}",
                    "已收：${paidAmount}", "${refunds}", "打印：${printTime}");
            case "RECEIPT" -> String.join("\n", "${storeName}", "收款小票", "单号：${billNo}", "包房：${roomNo}",
                    "${line}", "${payments}", "${refunds}", "${line}", "实收：${netAmount}", "打印：${printTime}");
            case "SHIFT" -> String.join("\n", "${storeName}", "交班单", "收银员：${cashier}", "上班：${openedAt}",
                    "交班：${closedAt}", "营业日：${businessDate}", "${line}", "${methods}", "${line}",
                    "备用金：${openingFloat}", "应有现金：${expectedCash}", "实点现金：${countedCash}", "差额：${cashDiff}",
                    "说明：${diffReason}", "打印：${printTime}");
            default -> throw new IllegalArgumentException(type);
        };
    }

    /** 校验模板变量，返回不认识的变量（空 = 合法） */
    public static List<String> unknownVars(String content) {
        List<String> unknown = new ArrayList<>();
        Matcher m = VAR.matcher(content);
        while (m.find()) {
            String v = m.group(1);
            if (!SCALAR_VARS.contains(v) && !LIST_VARS.contains(v)) {
                unknown.add(v);
            }
        }
        return unknown;
    }

    public static List<String> render(String content, Map<String, String> scalars, Map<String, List<Row>> lists) {
        List<String> out = new ArrayList<>();
        for (String raw : content.split("\n", -1)) {
            String line = raw.stripTrailing();
            Matcher whole = VAR.matcher(line.strip());
            if (whole.matches() && LIST_VARS.contains(whole.group(1))) {
                for (Row r : lists.getOrDefault(whole.group(1), List.of())) {
                    out.add(pad(r.left(), r.right()));
                }
                continue;
            }
            if (line.strip().equals("${line}")) {
                out.add("-".repeat(WIDTH));
                continue;
            }
            Matcher m = VAR.matcher(line);
            StringBuilder sb = new StringBuilder();
            while (m.find()) {
                m.appendReplacement(sb, Matcher.quoteReplacement(scalars.getOrDefault(m.group(1), "")));
            }
            m.appendTail(sb);
            out.add(sb.toString());
        }
        return out;
    }

    /** 左右对齐；放不下时右边另起一行靠右 */
    static String pad(String left, String right) {
        int lw = width(left);
        int rw = width(right);
        if (lw + rw + 1 <= WIDTH) {
            return left + " ".repeat(WIDTH - lw - rw) + right;
        }
        return left + "\n" + " ".repeat(Math.max(0, WIDTH - rw)) + right;
    }

    static int width(String s) {
        int w = 0;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            w += isWide(cp) ? 2 : 1;
            i += Character.charCount(cp);
        }
        return w;
    }

    private static boolean isWide(int cp) {
        Character.UnicodeScript script = Character.UnicodeScript.of(cp);
        return script == Character.UnicodeScript.HAN || script == Character.UnicodeScript.HIRAGANA
                || script == Character.UnicodeScript.KATAKANA || script == Character.UnicodeScript.HANGUL
                || (cp >= 0xFF00 && cp <= 0xFFEF) || (cp >= 0x3000 && cp <= 0x303F);
    }

    /** 金额：最小货币单位 → 带小数的字符串（按币种小数位，无浮点） */
    public static String money(long minor, String currency) {
        int digits;
        try {
            digits = Math.max(0, Currency.getInstance(currency).getDefaultFractionDigits());
        } catch (RuntimeException e) {
            digits = 2;
        }
        return BigDecimal.valueOf(minor, digits).toPlainString();
    }

}
