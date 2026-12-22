package cn.iocoder.yudao.module.audit.service.ai;

import cn.iocoder.yudao.module.audit.dal.dataobject.AnomalyEventDO;
import cn.iocoder.yudao.module.audit.dal.dataobject.StoreDailyDimDO;
import cn.iocoder.yudao.module.audit.dal.dataobject.StoreDailyReportDO;
import cn.iocoder.yudao.module.audit.service.auth.AuthCodes;
import org.springframework.stereotype.Component;

import java.util.*;

/**
 * 规则模板生成器：数字全部取自汇总表，按固定规则挑亮点、列异常、给建议，文字用模板拼。可完全离线运行、结果确定。
 */
@Component
public class TemplateAiReportGenerator implements AiReportGenerator {

    public static final String CODE = "TEMPLATE";

    private static final Map<String, String> LEVEL = Map.of(AnomalyEventDO.HIGH, "高", AnomalyEventDO.MEDIUM, "中",
            AnomalyEventDO.LOW, "低");
    private static final Map<String, String> PAY = Map.of("CASH", "现金", "STORED_VALUE", "储值", "WECHAT", "微信",
            "ALIPAY", "支付宝", "GROUPON", "团购");

    @Override
    public String code() {
        return CODE;
    }

    @Override
    public AiReport generate(Context ctx) {
        StoreDailyReportDO r = ctx.today();
        String cur = r.getCurrency();
        List<String> highlights = new ArrayList<>();
        List<String> anomalies = new ArrayList<>();
        List<String> suggestions = new ArrayList<>();

        // ---------- 亮点 ----------
        highlights.add(String.format("营收 %s %s，结清 %d 单，客单价 %s，接待 %d 位客人",
                AuthCodes.money(r.getRevenue(), cur), cur, r.getPaidBillCount(), AuthCodes.money(r.getAvgBill(), cur),
                r.getGuestCount()));
        if (ctx.previous() != null && ctx.previous().getRevenue() > 0) {
            long prev = ctx.previous().getRevenue();
            long bps = (r.getRevenue() - prev) * 10000 / prev;
            highlights.add(String.format("营收较上一营业日%s %s%%", bps >= 0 ? "增长" : "下降", pct(Math.abs(bps))));
        }
        List<StoreDailyDimDO> pay = byType(ctx.dims(), StoreDailyDimDO.PAY_METHOD);
        if (!pay.isEmpty()) {
            StringJoiner sj = new StringJoiner("，");
            pay.stream().sorted(Comparator.comparing(StoreDailyDimDO::getAmount).reversed())
                    .forEach(d -> sj.add(PAY.getOrDefault(d.getDimCode(), d.getDimCode()) + " " + AuthCodes.money(d.getAmount(), cur)));
            highlights.add("收款构成：" + sj);
        }
        byType(ctx.dims(), StoreDailyDimDO.ROOM).stream().filter(d -> d.getAmount() > 0)
                .max(Comparator.comparing(StoreDailyDimDO::getAmount))
                .ifPresent(d -> highlights.add(String.format("营收最高包房：%s（%s，%d 单）", d.getDimName(),
                        AuthCodes.money(d.getAmount(), cur), d.getQty())));
        highlights.add(String.format("包房利用率 %s%%（%d 间，占用 %d 分钟）", pct(r.getRoomUtilizationBps()), r.getRoomCount(),
                r.getRoomOccupiedMinutes()));
        byType(ctx.dims(), StoreDailyDimDO.TECHNICIAN).stream().filter(d -> d.getQty() > 0)
                .max(Comparator.comparing(StoreDailyDimDO::getAmount))
                .ifPresent(d -> highlights.add(String.format("业绩最高技师：%s，%d 个钟，写账 %s，提成 %s", d.getDimName(),
                        d.getQty(), AuthCodes.money(d.getAmount(), cur), AuthCodes.money(d.getExtraAmount(), cur))));
        if (r.getMemberBillCount() > 0) {
            long share = r.getRevenue() > 0 ? r.getMemberRevenue() * 10000 / r.getRevenue() : 0;
            highlights.add(String.format("会员消费 %d 单（%d 位会员），%s，占营收 %s%%", r.getMemberBillCount(),
                    r.getMemberCount(), AuthCodes.money(r.getMemberRevenue(), cur), pct(share)));
        }

        // ---------- 异常 ----------
        if (ctx.anomalies().isEmpty()) {
            anomalies.add("账实核对未发现异常");
        } else {
            anomalies.add(String.format("账实核对发现 %d 条异常（高等级 %d 条）", r.getAnomalyCount(), r.getAnomalyHighCount()));
            ctx.anomalies().stream()
                    .sorted(Comparator.comparing((AnomalyEventDO a) -> !AnomalyEventDO.HIGH.equals(a.getLevel())))
                    .limit(10)
                    .forEach(a -> anomalies.add(String.format("[%s] %s", LEVEL.getOrDefault(a.getLevel(), a.getLevel()), a.getTitle())));
        }
        if (r.getAuthDeniedCount() > 0) {
            anomalies.add(String.format("%d 次敏感操作因没有经理授权被拒", r.getAuthDeniedCount()));
        }
        if (r.getCancelledSessionCount() > 0) {
            anomalies.add(String.format("误开台取消 %d 次（其中授权取消 %d 次）", r.getCancelledSessionCount(),
                    r.getCancelOverrideCount()));
        }

        // ---------- 建议 ----------
        Set<String> types = new HashSet<>();
        ctx.anomalies().forEach(a -> types.add(a.getAnomalyType()));
        if (r.getAnomalyHighCount() > 0) {
            suggestions.add(String.format("请店长今日核查 %d 条高等级异常，并在系统中标记处理结果", r.getAnomalyHighCount()));
        }
        if (types.contains(AnomalyEventDO.POWER_NO_SESSION) || types.contains(AnomalyEventDO.SESSION_POWER_MISMATCH)) {
            suggestions.add("检查包房继电器与开台流程：通电无会话、开台与通电时长不符，常见于先开房后开台或关台后继续使用");
        }
        if (types.contains(AnomalyEventDO.CLOCK_NOT_BILLED)) {
            suggestions.add("核对技师钟单与账单：已下钟但未入账（或被冲销）的钟需补录或说明原因");
        }
        if (types.contains(AnomalyEventDO.OFFLINE_MISMATCH) || types.contains(AnomalyEventDO.OFFLINE_REJECTED)) {
            suggestions.add("核对断网期间的收银单：店内金额与云端不一致或未能补录的，请对照现金与小票处理");
        }
        if (types.contains(AnomalyEventDO.SONG_NO_SESSION)) {
            suggestions.add("关注有点歌却被误开台取消的包房，取消前应确认未实际使用");
        }
        if (r.getRevenue() > 0 && r.getDiscountAmount() * 10 > r.getRevenue()) {
            suggestions.add(String.format("折扣 %s 占营收 %s%%，建议复核折扣授权记录", AuthCodes.money(r.getDiscountAmount(), cur),
                    pct(r.getDiscountAmount() * 10000 / r.getRevenue())));
        }
        if (r.getRoomCount() > 0 && r.getRoomUtilizationBps() < 3000) {
            suggestions.add(String.format("包房利用率偏低（%s%%），可在低峰时段推出优惠套餐或会员活动", pct(r.getRoomUtilizationBps())));
        }
        if (r.getUnpaidBillCount() > 0) {
            suggestions.add(String.format("仍有 %d 张账单未结清，请跟进", r.getUnpaidBillCount()));
        }
        if (suggestions.isEmpty()) {
            suggestions.add("经营与账实核对均正常，保持当前运营节奏");
        }

        String title = String.format("%s %s 营业日报", ctx.storeName(), r.getBusinessDate());
        StringBuilder content = new StringBuilder(title).append("\n\n【亮点】\n");
        highlights.forEach(h -> content.append("- ").append(h).append('\n'));
        content.append("\n【异常】\n");
        anomalies.forEach(h -> content.append("- ").append(h).append('\n'));
        content.append("\n【建议】\n");
        suggestions.forEach(h -> content.append("- ").append(h).append('\n'));
        return new AiReport(CODE, title, highlights, anomalies, suggestions, content.toString());
    }

    private static List<StoreDailyDimDO> byType(List<StoreDailyDimDO> dims, String type) {
        return dims.stream().filter(d -> type.equals(d.getDimType())).toList();
    }

    /** 万分比 → 百分比（一位小数） */
    static String pct(long bps) {
        return String.format("%d.%d", bps / 100, (bps % 100) / 10);
    }

}
