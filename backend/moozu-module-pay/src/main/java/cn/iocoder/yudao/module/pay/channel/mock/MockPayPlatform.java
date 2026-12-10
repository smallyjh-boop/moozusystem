package cn.iocoder.yudao.module.pay.channel.mock;

import cn.hutool.core.util.IdUtil;
import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.module.pay.channel.MoozuChannelModels.*;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.LocalDate;
import java.util.*;

/**
 * 模拟的第三方平台（内存状态，进程重启即清空）：微信 / 支付宝的订单、退款、分账，美团 / 抖音的券码、核销、撤销，
 * 以及按营业日的对账单。由模拟通道实现调用；调试接口（仅 moozu.debug.pay-mock-enabled）用它模拟"顾客付款"、
 * "平台侧核销"等外部动作。不是正式代码路径，不做持久化。
 *
 * 回调签名：HMAC-SHA256(子商户密钥, 回调原文) 十六进制，放请求头 X-Mock-Signature。
 */
public class MockPayPlatform {

    public static final String SIGN_HEADER = "X-Mock-Signature";

    /** 支付订单（key = 通道|子商户|商户订单号） */
    static final class Order {
        String channel;
        String subMchId;
        String orderNo;
        long amount;
        String status; // PAYING / SUCCESS / CLOSED / FAILED
        String tradeNo;
        LocalDate businessDate;
        /** 出现在哪个自然日的对账单（默认 = 营业日；调试接口可改，模拟跨零点，E4） */
        LocalDate statementDate;
        final Map<String, Long> refunds = new LinkedHashMap<>();
        final Map<String, Long> shares = new LinkedHashMap<>();
    }

    /** 团购券（key = 平台|券码） */
    static final class Coupon {
        String platform;
        String subMchId;
        String code;
        String dealId;
        String dealName;
        long amount;
        String status; // VALID / USED
        String verifyId;
        String requestId;
        LocalDate verifyDate;
        boolean external;
    }

    /** 已撤销的核销（对账单 CANCEL 行） */
    record Cancelled(String platform, String subMchId, String code, String verifyId, long amount, LocalDate date) {
    }

    private final Map<String, Order> orders = new HashMap<>();
    private final Map<String, Coupon> coupons = new HashMap<>();
    private final List<Cancelled> cancels = new ArrayList<>();

    private static String okey(String channel, String subMchId, String orderNo) {
        return channel + "|" + subMchId + "|" + orderNo;
    }

    // ==================== 支付 ====================

    public synchronized CreateResult create(String channel, MerchantCredential m, CreateRequest req) {
        String k = okey(channel, m.subMchId(), req.orderNo());
        Order existing = orders.get(k);
        if (existing != null) { // 同一订单号重复下单：返回原结果（通道侧幂等）
            return new CreateResult(existing.status, existing.tradeNo, codeUrl(channel, existing), null);
        }
        Order o = new Order();
        o.channel = channel;
        o.subMchId = m.subMchId();
        o.orderNo = req.orderNo();
        o.amount = req.amount();
        o.businessDate = req.businessDate();
        o.tradeNo = channel.substring(0, 2) + IdUtil.getSnowflakeNextIdStr();
        o.status = "PAYING";
        if ("MICROPAY".equals(req.payMode())) {
            String code = req.authCode() == null ? "" : req.authCode();
            if (code.startsWith("fail")) {
                o.status = "FAILED";
                orders.put(k, o);
                return new CreateResult("FAILED", o.tradeNo, null, "付款码无效或余额不足（模拟）");
            }
            if (!code.startsWith("wait")) { // wait 开头：模拟顾客需输密码，支付中
                o.status = "SUCCESS";
            }
        }
        orders.put(k, o);
        return new CreateResult(o.status, o.tradeNo, codeUrl(channel, o), null);
    }

    private static String codeUrl(String channel, Order o) {
        return "PAYING".equals(o.status) ? "mock://" + channel.toLowerCase() + "/pay/" + o.orderNo : null;
    }

    public synchronized QueryResult query(String channel, String subMchId, String orderNo) {
        Order o = orders.get(okey(channel, subMchId, orderNo));
        return o == null ? new QueryResult("NOT_FOUND", null, 0) : new QueryResult(o.status, o.tradeNo, o.amount);
    }

    public synchronized boolean close(String channel, String subMchId, String orderNo) {
        Order o = orders.get(okey(channel, subMchId, orderNo));
        if (o == null) {
            return true;
        }
        if ("SUCCESS".equals(o.status)) {
            return false;
        }
        o.status = "CLOSED";
        return true;
    }

    /** 模拟顾客付款成功（调试接口）；已关闭的订单不能再付 */
    public synchronized boolean markPaid(String channel, String subMchId, String orderNo) {
        Order o = orders.get(okey(channel, subMchId, orderNo));
        if (o == null || "CLOSED".equals(o.status) || "FAILED".equals(o.status)) {
            return false;
        }
        o.status = "SUCCESS";
        return true;
    }

    /** 回调原文（JSON） */
    public synchronized String notifyBody(String channel, String subMchId, String orderNo) {
        Order o = orders.get(okey(channel, subMchId, orderNo));
        if (o == null) {
            return null;
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("orderNo", o.orderNo);
        body.put("channelTradeNo", o.tradeNo);
        body.put("subMchId", o.subMchId);
        body.put("amount", o.amount);
        body.put("status", o.status);
        body.put("ts", System.currentTimeMillis());
        body.put("nonce", IdUtil.fastSimpleUUID());
        return JsonUtils.toJsonString(body);
    }

    public synchronized RefundResult refund(String channel, String subMchId, RefundRequest req) {
        Order o = orders.get(okey(channel, subMchId, req.orderNo()));
        if (o == null || !"SUCCESS".equals(o.status)) {
            return new RefundResult("FAILED", null, "订单未支付");
        }
        if (o.refunds.containsKey(req.refundNo())) { // 同一退款单号重试：幂等
            return new RefundResult("SUCCESS", "R" + req.refundNo(), null);
        }
        long refunded = o.refunds.values().stream().mapToLong(Long::longValue).sum();
        long shared = o.shares.values().stream().mapToLong(Long::longValue).sum();
        if (refunded + req.refundAmount() > o.amount - shared) {
            return new RefundResult("FAILED", null, "可退金额不足（已退 " + refunded + "，分账未回退 " + shared + "）");
        }
        o.refunds.put(req.refundNo(), req.refundAmount());
        return new RefundResult("SUCCESS", "R" + req.refundNo(), null);
    }

    public synchronized RefundResult queryRefund(String channel, String subMchId, String orderNo, String refundNo) {
        Order o = orders.get(okey(channel, subMchId, orderNo));
        if (o == null || !o.refunds.containsKey(refundNo)) {
            return new RefundResult("FAILED", null, "退款单不存在");
        }
        return new RefundResult("SUCCESS", "R" + refundNo, null);
    }

    public synchronized void profitShare(String channel, String subMchId, String orderNo, String shareNo, long amount) {
        Order o = orders.get(okey(channel, subMchId, orderNo));
        if (o == null || !"SUCCESS".equals(o.status)) {
            throw new IllegalStateException("订单未支付，不能分账");
        }
        o.shares.putIfAbsent(shareNo, amount);
    }

    public synchronized void profitShareReturn(String channel, String subMchId, String orderNo, String shareNo) {
        Order o = orders.get(okey(channel, subMchId, orderNo));
        if (o != null) {
            o.shares.remove(shareNo);
        }
    }

    /** 调试：把订单放到另一个自然日的对账单里（模拟营业日跨零点：凌晨付款的单出现在次日通道账单，E4） */
    public synchronized boolean setStatementDate(String channel, String subMchId, String orderNo, LocalDate date) {
        Order o = orders.get(okey(channel, subMchId, orderNo));
        if (o == null) {
            return false;
        }
        o.statementDate = date;
        return true;
    }

    public synchronized List<StatementLine> payStatement(String channel, String subMchId, LocalDate date) {
        List<StatementLine> lines = new ArrayList<>();
        for (Order o : orders.values()) {
            if (!o.channel.equals(channel) || !o.subMchId.equals(subMchId) || !date.equals(o.statementDate != null ? o.statementDate : o.businessDate)
                    || !"SUCCESS".equals(o.status)) {
                continue;
            }
            lines.add(new StatementLine("PAY", o.orderNo, o.tradeNo, o.amount));
            o.refunds.forEach((no, amt) -> lines.add(new StatementLine("REFUND", o.orderNo, no, amt)));
        }
        lines.sort(Comparator.comparing(StatementLine::refNo).thenComparing(StatementLine::type));
        return lines;
    }

    // ==================== 团购 ====================

    /** 发券（调试接口：模拟顾客在平台买了团购套餐） */
    public synchronized List<String> issueCoupons(String platform, String subMchId, String dealName, long amount, int count) {
        List<String> codes = new ArrayList<>();
        String dealId = platform.substring(0, 2) + "D" + Math.abs(dealName.hashCode());
        for (int i = 0; i < count; i++) {
            Coupon c = new Coupon();
            c.platform = platform;
            c.subMchId = subMchId;
            c.code = (platform.equals("MEITUAN") ? "MT" : "DY") + (100000000000L + new Random().nextLong(899999999999L));
            c.dealId = dealId;
            c.dealName = dealName;
            c.amount = amount;
            c.status = "VALID";
            coupons.put(platform + "|" + c.code, c);
            codes.add(c.code);
        }
        return codes;
    }

    public synchronized CouponInfo prepare(String platform, String subMchId, String code) {
        Coupon c = coupons.get(platform + "|" + code);
        if (c == null || !c.subMchId.equals(subMchId)) {
            return new CouponInfo(code, "NOT_FOUND", null, null, 0);
        }
        return new CouponInfo(code, c.status, c.dealId, c.dealName, c.amount);
    }

    public synchronized RedeemResult redeem(String platform, String subMchId, String code, String requestId,
                                            LocalDate date, boolean external) {
        Coupon c = coupons.get(platform + "|" + code);
        if (c == null || !c.subMchId.equals(subMchId)) {
            return new RedeemResult(false, null, "券码不存在");
        }
        if ("USED".equals(c.status)) {
            if (requestId != null && requestId.equals(c.requestId)) { // 同一请求重试：幂等
                return new RedeemResult(true, c.verifyId, null);
            }
            return new RedeemResult(false, null, "券码已使用");
        }
        c.status = "USED";
        c.requestId = requestId;
        c.verifyId = "V" + IdUtil.getSnowflakeNextIdStr();
        c.verifyDate = date;
        c.external = external;
        return new RedeemResult(true, c.verifyId, null);
    }

    public synchronized boolean cancel(String platform, String subMchId, String code, String verifyId) {
        Coupon c = coupons.get(platform + "|" + code);
        if (c == null || !c.subMchId.equals(subMchId) || !"USED".equals(c.status) || !Objects.equals(verifyId, c.verifyId)) {
            return false;
        }
        cancels.add(new Cancelled(platform, subMchId, code, verifyId, c.amount, c.verifyDate));
        c.status = "VALID";
        c.verifyId = null;
        c.requestId = null;
        c.verifyDate = null;
        return true;
    }

    public synchronized List<StatementLine> grouponStatement(String platform, String subMchId, LocalDate date) {
        List<StatementLine> lines = new ArrayList<>();
        for (Coupon c : coupons.values()) {
            if (c.platform.equals(platform) && c.subMchId.equals(subMchId) && "USED".equals(c.status)
                    && date.equals(c.verifyDate)) {
                lines.add(new StatementLine("VERIFY", c.code, c.verifyId, c.amount));
            }
        }
        for (Cancelled x : cancels) {
            if (x.platform().equals(platform) && x.subMchId().equals(subMchId) && date.equals(x.date())) {
                lines.add(new StatementLine("VERIFY", x.code(), x.verifyId(), x.amount()));
                lines.add(new StatementLine("CANCEL", x.code(), x.verifyId(), x.amount()));
            }
        }
        lines.sort(Comparator.comparing(StatementLine::refNo).thenComparing(StatementLine::type));
        return lines;
    }

    // ==================== 签名 ====================

    public static String sign(String secret, String body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

}
