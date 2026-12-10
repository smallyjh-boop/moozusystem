package cn.iocoder.yudao.module.pay.channel.wechat;

import cn.hutool.core.util.StrUtil;
import cn.hutool.crypto.digest.DigestUtil;
import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.module.pay.channel.MoozuChannelModels.*;
import cn.iocoder.yudao.module.pay.channel.MoozuPayChannelClient;
import cn.iocoder.yudao.module.pay.framework.MoozuPayMethods;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.PublicKey;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.pay.enums.MoozuPayErrorCodes.PAY_CHANNEL_ERROR;
import static cn.iocoder.yudao.module.pay.enums.MoozuPayErrorCodes.PAY_NOTIFY_BAD_SIGN;

/**
 * 真实微信支付 APIv3 服务商模式通道（sp_mchid + sub_mchid）。按官方文档：
 * <ul>
 *     <li>下单：JSAPI {@code /v3/pay/partner/transactions/jsapi}（返回 wx.requestPayment 参数并签名）、
 *     Native {@code …/native}（收银台主扫二维码）、付款码 {@code …/codepay}（被扫；USERPAYING / 结果未知时轮询查询，超时撤销 {@code …/reverse}）</li>
 *     <li>查询 {@code GET …/out-trade-no/{单号}}、关单 {@code POST …/close}（ORDERPAID → 返回 false）</li>
 *     <li>退款 {@code POST /v3/refund/domestic/refunds}（同一退款单号幂等）、查询退款 {@code GET …/refunds/{退款单号}}</li>
 *     <li>回调：Wechatpay-Serial 选验签公钥（微信支付公钥 / 平台证书），验签后 APIv3 密钥 AEAD_AES_256_GCM 解密；核对 sp_mchid / sub_mchid</li>
 *     <li>交易账单 {@code GET /v3/bill/tradebill} → download_url 下载（SHA1 校验）→ 解析为 StatementLine</li>
 *     <li>分账 {@code POST /v3/profitsharing/orders}、分账回退 {@code POST /v3/profitsharing/return-orders}</li>
 * </ul>
 * 所有 2xx 应答都验签。超时、重试只用于查询类（GET）接口；下单 / 退款等写接口网络异常抛 PAY_CHANNEL_ERROR，调用方保持"处理中"等查询。
 * 日志只记单号与错误码，不记请求头、密钥、付款码。
 */
@Slf4j
public class WechatPayV3ChannelClient implements MoozuPayChannelClient {

    private static final String PARTNER = "/v3/pay/partner/transactions";
    /** 结果未知、应保持处理中并重试 / 查询的错误码 */
    private static final Set<String> UNKNOWN_CODES = Set.of("SYSTEMERROR", "BANKERROR", "FREQUENCY_LIMITED",
            "SYSTEM_ERROR", "RATELIMIT_EXCEEDED");

    private final Function<MerchantCredential, WechatPayV3Config> configResolver;
    private final Clock clock;
    private final Sleeper sleeper;
    private final Map<String, HttpClient> httpClients = new ConcurrentHashMap<>();
    /** 平台证书缓存：服务商商户号 → (序列号 → 公钥) */
    private final Map<String, Map<String, PublicKey>> platformCerts = new ConcurrentHashMap<>();

    /** 付款码轮询的等待（测试替换） */
    public interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    public WechatPayV3ChannelClient(Function<MerchantCredential, WechatPayV3Config> configResolver, Clock clock, Sleeper sleeper) {
        this.configResolver = configResolver;
        this.clock = clock;
        this.sleeper = sleeper;
    }

    @Override
    public String channel() {
        return MoozuPayMethods.WECHAT;
    }

    // ==================== 下单 ====================

    @Override
    public CreateResult create(MerchantCredential merchant, CreateRequest request) {
        WechatPayV3Config cfg = configResolver.apply(merchant);
        if ("MICROPAY".equals(request.payMode())) {
            return codepay(cfg, merchant, request);
        }
        Map<String, Object> body = baseOrder(cfg, merchant, request);
        body.put("notify_url", request.notifyUrl());
        Resp r = call(cfg, "POST", PARTNER + "/native", JsonUtils.toJsonString(body), false);
        if (r.ok()) {
            return new CreateResult("PAYING", null, str(r.json(), "code_url"), null);
        }
        return createError(cfg, merchant, request.orderNo(), r);
    }

    @Override
    public JsapiResult createJsapi(MerchantCredential merchant, CreateRequest request, String payerAppId, String payerOpenId) {
        WechatPayV3Config cfg = configResolver.apply(merchant);
        Map<String, Object> body = baseOrder(cfg, merchant, request);
        body.put("notify_url", request.notifyUrl());
        String appId;
        if (StrUtil.isNotBlank(payerAppId) && payerAppId.equals(cfg.spAppId())) {
            appId = cfg.spAppId();
            body.put("payer", Map.of("sp_openid", payerOpenId));
        } else {
            appId = StrUtil.blankToDefault(payerAppId, merchant.subAppId());
            body.put("sub_appid", appId);
            body.put("payer", Map.of("sub_openid", payerOpenId));
        }
        Resp r = call(cfg, "POST", PARTNER + "/jsapi", JsonUtils.toJsonString(body), false);
        if (r.ok()) {
            String prepayId = str(r.json(), "prepay_id");
            return new JsapiResult("PAYING", null, WechatPayV3Support.jsapiPayParams(appId, cfg.privateKey(), prepayId), null);
        }
        CreateResult c = createError(cfg, merchant, request.orderNo(), r);
        return new JsapiResult(c.status(), c.channelTradeNo(), null, c.failReason());
    }

    private Map<String, Object> baseOrder(WechatPayV3Config cfg, MerchantCredential merchant, CreateRequest request) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("sp_appid", cfg.spAppId());
        body.put("sp_mchid", cfg.spMchId());
        if (StrUtil.isNotBlank(merchant.subAppId())) {
            body.put("sub_appid", merchant.subAppId());
        }
        body.put("sub_mchid", merchant.subMchId());
        body.put("description", StrUtil.maxLength(StrUtil.blankToDefault(request.description(), "消费"), 120));
        body.put("out_trade_no", request.orderNo());
        body.put("amount", Map.of("total", request.amount(), "currency", StrUtil.blankToDefault(request.currency(), "CNY")));
        return body;
    }

    /** 下单失败应答：ORDERPAID 以查询结果为准；结果未知（系统错误、限频）抛异常保持支付中；其他业务错误 = 失败 */
    private CreateResult createError(WechatPayV3Config cfg, MerchantCredential merchant, String orderNo, Resp r) {
        if ("ORDERPAID".equals(r.code())) {
            QueryResult q = query(merchant, orderNo);
            if ("SUCCESS".equals(q.status())) {
                return new CreateResult("SUCCESS", q.channelTradeNo(), null, null);
            }
        }
        throwIfUnknown(r);
        log.warn("[pay-wx] 下单失败 order={} code={}", orderNo, r.code());
        return new CreateResult("FAILED", null, null, r.reason());
    }

    /** 付款码（被扫）：直接成功 / USERPAYING 或结果未知 → 轮询查询，超时撤销 */
    private CreateResult codepay(WechatPayV3Config cfg, MerchantCredential merchant, CreateRequest request) {
        Map<String, Object> body = baseOrder(cfg, merchant, request);
        body.put("payer", Map.of("auth_code", request.authCode()));
        body.put("scene_info", Map.of("store_info", Map.of("out_id", merchant.subMchId())));
        Resp r;
        try {
            r = call(cfg, "POST", PARTNER + "/codepay", JsonUtils.toJsonString(body), false);
        } catch (ServiceException e) {
            // 网络异常：扣款结果未知，按支付中处理（轮询 + 超时撤销）
            return pollMicropay(cfg, merchant, request.orderNo());
        }
        if (r.ok()) {
            String state = str(r.json(), "trade_state");
            if ("SUCCESS".equals(state)) {
                return new CreateResult("SUCCESS", str(r.json(), "transaction_id"), null, null);
            }
            if ("PAYERROR".equals(state)) {
                return new CreateResult("FAILED", null, null, StrUtil.blankToDefault(str(r.json(), "trade_state_desc"), state));
            }
            return pollMicropay(cfg, merchant, request.orderNo());
        }
        if ("USERPAYING".equals(r.code()) || UNKNOWN_CODES.contains(r.code()) || r.status() >= 500) {
            return pollMicropay(cfg, merchant, request.orderNo());
        }
        if ("ORDERPAID".equals(r.code())) {
            return createError(cfg, merchant, request.orderNo(), r);
        }
        log.warn("[pay-wx] 付款码支付失败 order={} code={}", request.orderNo(), r.code());
        return new CreateResult("FAILED", null, null, r.reason());
    }

    private CreateResult pollMicropay(WechatPayV3Config cfg, MerchantCredential merchant, String orderNo) {
        long deadline = clock.millis() + cfg.micropayTimeoutSeconds() * 1000L;
        while (clock.millis() < deadline) {
            try {
                sleeper.sleep(cfg.micropayPollIntervalMs());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return new CreateResult("PAYING", null, null, null);
            }
            CreateResult done = micropayOutcome(merchant, orderNo);
            if (done != null) {
                return done;
            }
        }
        // 超时：撤销前最后查一次，已付就按成功（撤销已支付订单会退款）
        CreateResult done = micropayOutcome(merchant, orderNo);
        if (done != null) {
            return done;
        }
        for (int i = 0; i < 2; i++) {
            Resp rev;
            try {
                rev = call(cfg, "POST", PARTNER + "/out-trade-no/" + enc(orderNo) + "/reverse",
                        JsonUtils.toJsonString(Map.of("sp_mchid", cfg.spMchId(), "sub_mchid", merchant.subMchId())), false);
            } catch (ServiceException e) {
                continue;
            }
            if (rev.ok()) {
                log.info("[pay-wx] 付款码超时已撤销 order={}", orderNo);
                return new CreateResult("FAILED", null, null, "顾客未在 " + cfg.micropayTimeoutSeconds() + " 秒内完成支付，已撤销");
            }
            if (!UNKNOWN_CODES.contains(rev.code()) && rev.status() < 500) {
                log.warn("[pay-wx] 付款码撤销失败 order={} code={}", orderNo, rev.code());
                break;
            }
        }
        // 撤销结果未知：保持支付中，由查询 / 关单收尾
        return new CreateResult("PAYING", null, null, null);
    }

    private CreateResult micropayOutcome(MerchantCredential merchant, String orderNo) {
        QueryResult q;
        try {
            q = query(merchant, orderNo);
        } catch (ServiceException e) {
            return null;
        }
        return switch (q.status()) {
            case "SUCCESS" -> new CreateResult("SUCCESS", q.channelTradeNo(), null, null);
            case "FAILED", "CLOSED" -> new CreateResult("FAILED", q.channelTradeNo(), null, "支付失败或已撤销");
            default -> null;
        };
    }

    // ==================== 查询 / 关单 ====================

    @Override
    public QueryResult query(MerchantCredential merchant, String orderNo) {
        WechatPayV3Config cfg = configResolver.apply(merchant);
        Resp r = call(cfg, "GET", PARTNER + "/out-trade-no/" + enc(orderNo) + "?sp_mchid=" + enc(cfg.spMchId())
                + "&sub_mchid=" + enc(merchant.subMchId()), "", true);
        if (!r.ok()) {
            if (r.status() == 404 || "ORDER_NOT_EXIST".equals(r.code()) || "ORDERNOTEXIST".equals(r.code())) {
                return new QueryResult("NOT_FOUND", null, 0);
            }
            throw channelError(r);
        }
        Map<String, Object> m = r.json();
        String state = str(m, "trade_state");
        String status = switch (state == null ? "" : state) {
            case "SUCCESS", "REFUND" -> "SUCCESS";
            case "NOTPAY", "USERPAYING", "ACCEPT" -> "PAYING";
            case "CLOSED", "REVOKED" -> "CLOSED";
            case "PAYERROR" -> "FAILED";
            default -> "PAYING";
        };
        return new QueryResult(status, str(m, "transaction_id"), amountTotal(m));
    }

    @Override
    public boolean close(MerchantCredential merchant, String orderNo) {
        WechatPayV3Config cfg = configResolver.apply(merchant);
        Resp r = call(cfg, "POST", PARTNER + "/out-trade-no/" + enc(orderNo) + "/close",
                JsonUtils.toJsonString(Map.of("sp_mchid", cfg.spMchId(), "sub_mchid", merchant.subMchId())), false);
        if (r.ok()) {
            return true;
        }
        if ("ORDERPAID".equals(r.code())) {
            return false;
        }
        if ("ORDER_CLOSED".equals(r.code()) || "ORDERCLOSED".equals(r.code())) {
            return true;
        }
        throw channelError(r);
    }

    // ==================== 退款 ====================

    @Override
    public RefundResult refund(MerchantCredential merchant, RefundRequest request) {
        WechatPayV3Config cfg = configResolver.apply(merchant);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("sub_mchid", merchant.subMchId());
        body.put("out_trade_no", request.orderNo());
        body.put("out_refund_no", request.refundNo());
        if (StrUtil.isNotBlank(request.reason())) {
            body.put("reason", StrUtil.maxLength(request.reason(), 80));
        }
        if (StrUtil.isNotBlank(request.notifyUrl())) {
            body.put("notify_url", request.notifyUrl());
        }
        body.put("amount", Map.of("refund", request.refundAmount(), "total", request.totalAmount(), "currency", "CNY"));
        Resp r = call(cfg, "POST", "/v3/refund/domestic/refunds", JsonUtils.toJsonString(body), false);
        if (r.ok()) {
            return refundResult(r.json());
        }
        throwIfUnknown(r);
        if ("NOT_ENOUGH".equals(r.code())) {
            // 子商户可用余额不足：保持处理中，补单查询发现没有这笔退款会用同一退款单号重新发起
            return new RefundResult("PROCESSING", null, r.reason());
        }
        log.warn("[pay-wx] 退款失败 refund={} code={}", request.refundNo(), r.code());
        return new RefundResult("FAILED", null, r.reason());
    }

    @Override
    public RefundResult queryRefund(MerchantCredential merchant, String orderNo, String refundNo) {
        WechatPayV3Config cfg = configResolver.apply(merchant);
        Resp r = call(cfg, "GET", "/v3/refund/domestic/refunds/" + enc(refundNo) + "?sub_mchid=" + enc(merchant.subMchId()),
                "", true);
        if (!r.ok()) {
            if (r.status() == 404 || "RESOURCE_NOT_EXISTS".equals(r.code())) {
                return new RefundResult("FAILED", null, "通道无此退款");
            }
            throw channelError(r);
        }
        return refundResult(r.json());
    }

    private static RefundResult refundResult(Map<String, Object> m) {
        String status = str(m, "status");
        return switch (status == null ? "" : status) {
            case "SUCCESS" -> new RefundResult("SUCCESS", str(m, "refund_id"), null);
            case "CLOSED" -> new RefundResult("FAILED", str(m, "refund_id"), "退款已关闭");
            // ABNORMAL（顾客卡作废等）需人工到商户平台处理，保持处理中
            default -> new RefundResult("PROCESSING", str(m, "refund_id"), "ABNORMAL".equals(status) ? "退款异常，需人工处理" : null);
        };
    }

    // ==================== 回调 ====================

    @Override
    public String peekOrderNo(String body) {
        return null;
    }

    /** 用候选子商户的 APIv3 密钥解密定位订单号（支付、退款回调都有 out_trade_no） */
    @Override
    public String peekOrderNo(String body, List<MerchantCredential> candidates) {
        for (MerchantCredential c : candidates) {
            try {
                Object no = WechatPayV3Support.decryptResource(configResolver.apply(c).apiV3Key(), body).get("out_trade_no");
                if (no != null) {
                    return String.valueOf(no);
                }
            } catch (RuntimeException ignored) {
                // 不是这个服务商的密钥，试下一个
            }
        }
        return null;
    }

    @Override
    @SuppressWarnings("unchecked")
    public NotifyResult verifyNotify(MerchantCredential merchant, Map<String, String> headers, String body) {
        WechatPayV3Config cfg = configResolver.apply(merchant);
        Map<String, Object> tx = verifyAndDecrypt(cfg, merchant, headers, body);
        String state = str(tx, "trade_state");
        return new NotifyResult(str(tx, "out_trade_no"), str(tx, "transaction_id"), state, amountTotal(tx));
    }

    @Override
    public RefundNotifyResult verifyRefundNotify(MerchantCredential merchant, Map<String, String> headers, String body) {
        WechatPayV3Config cfg = configResolver.apply(merchant);
        Map<String, Object> tx = verifyAndDecrypt(cfg, merchant, headers, body);
        if (tx.get("out_refund_no") == null) {
            throw exception(PAY_NOTIFY_BAD_SIGN);
        }
        long refund = 0;
        if (tx.get("amount") instanceof Map<?, ?> a && a.get("refund") instanceof Number n) {
            refund = n.longValue();
        }
        return new RefundNotifyResult(str(tx, "out_trade_no"), str(tx, "out_refund_no"), str(tx, "refund_id"),
                str(tx, "refund_status"), refund);
    }

    private Map<String, Object> verifyAndDecrypt(WechatPayV3Config cfg, MerchantCredential merchant,
                                                 Map<String, String> headers, String body) {
        String serial = header(headers, "Wechatpay-Serial");
        PublicKey key = serial == null ? null : verifyKey(cfg, serial, true);
        if (key == null) {
            throw exception(PAY_NOTIFY_BAD_SIGN);
        }
        WechatPayV3Support.verifyNotify(key, header(headers, "Wechatpay-Timestamp"), header(headers, "Wechatpay-Nonce"),
                header(headers, "Wechatpay-Signature"), body, clock.instant());
        Map<String, Object> tx = WechatPayV3Support.decryptResource(cfg.apiV3Key(), body);
        // 服务商回调里 sp_mchid / sub_mchid 必须是本服务商、下单时的子商户（防止拿别的子商户的通知冒充）
        if (!cfg.spMchId().equals(str(tx, "sp_mchid")) || !merchant.subMchId().equals(str(tx, "sub_mchid"))) {
            throw exception(PAY_NOTIFY_BAD_SIGN);
        }
        return tx;
    }

    @Override
    public String notifyAck() {
        // v3 回调应答：HTTP 200/204 即成功；带个 JSON 方便排查
        return "{\"code\":\"SUCCESS\",\"message\":\"成功\"}";
    }

    // ==================== 分账 ====================

    @Override
    public void profitShare(MerchantCredential merchant, String orderNo, String shareNo, List<ProfitShareReceiver> receivers) {
        WechatPayV3Config cfg = configResolver.apply(merchant);
        QueryResult q = query(merchant, orderNo);
        if (!"SUCCESS".equals(q.status()) || q.channelTradeNo() == null) {
            throw exception(PAY_CHANNEL_ERROR, "订单未支付，不能分账");
        }
        List<Map<String, Object>> list = new ArrayList<>();
        for (ProfitShareReceiver r : receivers) {
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("type", r.account().matches("\\d+") ? "MERCHANT_ID" : "PERSONAL_OPENID");
            x.put("account", r.account());
            x.put("amount", r.amount());
            x.put("description", StrUtil.maxLength(StrUtil.blankToDefault(r.description(), "分账"), 80));
            list.add(x);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("sub_mchid", merchant.subMchId());
        body.put("appid", cfg.spAppId());
        body.put("transaction_id", q.channelTradeNo());
        body.put("out_order_no", shareNo);
        body.put("receivers", list);
        body.put("unfreeze_unsplit", true);
        Resp r = call(cfg, "POST", "/v3/profitsharing/orders", JsonUtils.toJsonString(body), false);
        if (!r.ok()) {
            throw channelError(r);
        }
    }

    @Override
    public void profitShareReturn(MerchantCredential merchant, String orderNo, String shareNo, long amount) {
        WechatPayV3Config cfg = configResolver.apply(merchant);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("sub_mchid", merchant.subMchId());
        body.put("out_order_no", shareNo);
        body.put("out_return_no", "R" + shareNo);
        body.put("return_mchid", cfg.profitShareReturnMchId());
        body.put("amount", amount);
        body.put("description", "退款前分账回退");
        Resp r = call(cfg, "POST", "/v3/profitsharing/return-orders", JsonUtils.toJsonString(body), false);
        if (!r.ok()) {
            throw channelError(r);
        }
        if ("FAILED".equals(str(r.json(), "result"))) {
            throw exception(PAY_CHANNEL_ERROR, "分账回退失败：" + str(r.json(), "fail_reason"));
        }
    }

    // ==================== 对账单 ====================

    /** 交易账单（按微信自然日 bill_date，子商户维度，ALL 含支付与退款） */
    @Override
    public List<StatementLine> statement(MerchantCredential merchant, LocalDate date) {
        WechatPayV3Config cfg = configResolver.apply(merchant);
        Resp r = call(cfg, "GET", "/v3/bill/tradebill?bill_date=" + date + "&sub_mchid=" + enc(merchant.subMchId())
                + "&bill_type=ALL", "", true);
        if (!r.ok()) {
            if ("NO_STATEMENT_EXIST".equals(r.code())) {
                return List.of();
            }
            throw channelError(r);
        }
        String url = str(r.json(), "download_url");
        URI uri = URI.create(url);
        String pathAndQuery = uri.getRawPath() + (uri.getRawQuery() == null ? "" : "?" + uri.getRawQuery());
        Resp file = send(cfg, "GET", uri, pathAndQuery, "", true, false);
        if (!file.ok()) {
            throw channelError(file);
        }
        String hash = str(r.json(), "hash_value");
        if (hash != null && "SHA1".equalsIgnoreCase(str(r.json(), "hash_type"))
                && !hash.equalsIgnoreCase(DigestUtil.sha1Hex(file.body()))) {
            throw exception(PAY_CHANNEL_ERROR, "账单文件摘要不符");
        }
        return parseTradeBill(file.body(), merchant.subMchId());
    }

    /**
     * 解析交易账单 CSV：首行表头，每个字段前有反引号；"总交易单数" 起为汇总行。
     * 支付行（交易状态 SUCCESS）→ PAY(商户订单号, 微信订单号, 订单金额)；退款行（REFUND）→ REFUND(商户订单号, 商户退款单号, 退款金额)。
     * 金额元 → 分（BigDecimal，不用浮点）。只取本子商户的行。
     */
    public static List<StatementLine> parseTradeBill(String csv, String subMchId) {
        List<StatementLine> lines = new ArrayList<>();
        String[] rows = csv.replace("﻿", "").split("\r?\n");
        if (rows.length == 0) {
            return lines;
        }
        List<String> header = Arrays.stream(rows[0].split(",", -1)).map(String::trim).toList();
        for (int i = 1; i < rows.length; i++) {
            String row = rows[i];
            if (row.isBlank()) {
                continue;
            }
            if (row.startsWith("总交易单数")) {
                break;
            }
            String[] f = row.split(",", -1);
            Function<String, String> col = name -> {
                int idx = header.indexOf(name);
                return idx < 0 || idx >= f.length ? null : StrUtil.removePrefix(f[idx].trim(), "`");
            };
            String sub = col.apply("特约商户号");
            if (sub != null && !sub.isEmpty() && subMchId != null && !subMchId.equals(sub)) {
                continue;
            }
            String state = col.apply("交易状态");
            if ("SUCCESS".equals(state)) {
                String amt = StrUtil.blankToDefault(col.apply("订单金额"), col.apply("应结订单金额"));
                lines.add(new StatementLine("PAY", col.apply("商户订单号"), col.apply("微信订单号"), yuanToFen(amt)));
            } else if ("REFUND".equals(state)) {
                String amt = StrUtil.blankToDefault(col.apply("申请退款金额"), col.apply("退款金额"));
                lines.add(new StatementLine("REFUND", col.apply("商户订单号"), col.apply("商户退款单号"), yuanToFen(amt)));
            }
        }
        lines.sort(Comparator.comparing(StatementLine::refNo).thenComparing(StatementLine::type));
        return lines;
    }

    static long yuanToFen(String yuan) {
        return StrUtil.isBlank(yuan) ? 0 : new BigDecimal(yuan.trim()).movePointRight(2).longValueExact();
    }

    // ==================== HTTP ====================

    /** 应答：status、原文、错误码 / 信息（非 2xx） */
    record Resp(int status, String body, String code, String message) {
        boolean ok() {
            return status >= 200 && status < 300;
        }

        Map<String, Object> json() {
            return StrUtil.isBlank(body) ? Map.of() : JsonUtils.parseMap(body);
        }

        String reason() {
            return code == null ? "HTTP " + status : code + "：" + StrUtil.nullToEmpty(message);
        }
    }

    private Resp call(WechatPayV3Config cfg, String method, String pathAndQuery, String body, boolean retryable) {
        return send(cfg, method, URI.create(cfg.baseUrl() + pathAndQuery), pathAndQuery, body, retryable, true);
    }

    private Resp send(WechatPayV3Config cfg, String method, URI uri, String signPath, String body, boolean retryable,
                      boolean verifyResponse) {
        int attempts = retryable ? 1 + Math.max(0, cfg.queryRetries()) : 1;
        for (int i = 1; ; i++) {
            try {
                Resp r = sendOnce(cfg, method, uri, signPath, body, verifyResponse);
                if (r.status() >= 500 && i < attempts) {
                    continue;
                }
                return r;
            } catch (IOException e) {
                if (i >= attempts) {
                    log.warn("[pay-wx] 网络异常 {} {}：{}", method, uri.getPath(), e.getClass().getSimpleName());
                    throw exception(PAY_CHANNEL_ERROR, "网络异常");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw exception(PAY_CHANNEL_ERROR, "请求被中断");
            }
        }
    }

    private Resp sendOnce(WechatPayV3Config cfg, String method, URI uri, String signPath, String body, boolean verifyResponse)
            throws IOException, InterruptedException {
        HttpClient http = httpClients.computeIfAbsent(cfg.connectTimeoutMs() + "", k -> HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(cfg.connectTimeoutMs())).followRedirects(HttpClient.Redirect.NEVER).build());
        HttpRequest.Builder b = HttpRequest.newBuilder(uri).timeout(Duration.ofMillis(cfg.readTimeoutMs()))
                .header("Authorization", WechatPayV3Support.authorization(cfg.privateKey(), cfg.spMchId(),
                        cfg.merchantSerialNo(), method, signPath, body))
                .header("Accept", "application/json")
                .header("User-Agent", "moozu-pay/1.0");
        if (cfg.publicKeyId() != null && WechatPayV3Config.VERIFY_PUBLIC_KEY.equals(cfg.verifyMode())) {
            b.header("Wechatpay-Serial", cfg.publicKeyId());
        }
        if ("GET".equals(method)) {
            b.GET();
        } else {
            b.header("Content-Type", "application/json");
            b.method(method, HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        }
        HttpResponse<String> resp = http.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        String text = resp.body() == null ? "" : resp.body();
        int status = resp.statusCode();
        if (status >= 200 && status < 300) {
            if (verifyResponse && !text.isEmpty()) {
                verifyResponse(cfg, resp, text, signPath.startsWith("/v3/certificates") ? text : null);
            }
            return new Resp(status, text, null, null);
        }
        String code = null;
        String message = null;
        try {
            Map<String, Object> err = JsonUtils.parseMap(text);
            code = err == null ? null : str(err, "code");
            message = err == null ? null : str(err, "message");
        } catch (RuntimeException ignored) {
            // 非 JSON 错误页
        }
        return new Resp(status, text, code, message);
    }

    /** 应答验签（时间戳\n随机串\n报文\n）；平台证书下载的应答用其自带证书引导 */
    private void verifyResponse(WechatPayV3Config cfg, HttpResponse<String> resp, String body, String certBootstrap) {
        String serial = resp.headers().firstValue("Wechatpay-Serial").orElse(null);
        String ts = resp.headers().firstValue("Wechatpay-Timestamp").orElse(null);
        String nonce = resp.headers().firstValue("Wechatpay-Nonce").orElse(null);
        String sig = resp.headers().firstValue("Wechatpay-Signature").orElse(null);
        PublicKey key = null;
        if (serial != null) {
            key = certBootstrap != null ? parseCertificates(cfg, certBootstrap).get(serial) : verifyKey(cfg, serial, true);
        }
        if (key == null || ts == null || nonce == null || sig == null
                || !WechatPayV3Support.verify(key, ts + "\n" + nonce + "\n" + body + "\n", sig)) {
            log.warn("[pay-wx] 应答验签失败 serial={}", serial);
            throw exception(PAY_CHANNEL_ERROR, "应答验签失败");
        }
    }

    /** 按序列号取验签公钥：微信支付公钥模式只认配置的公钥 ID；平台证书模式查缓存，没有则下载一次 */
    private PublicKey verifyKey(WechatPayV3Config cfg, String serial, boolean allowDownload) {
        if (WechatPayV3Config.VERIFY_PUBLIC_KEY.equals(cfg.verifyMode())) {
            return serial.equals(cfg.publicKeyId()) ? cfg.publicKey() : null;
        }
        Map<String, PublicKey> cache = platformCerts.computeIfAbsent(cfg.spMchId(), k -> new ConcurrentHashMap<>());
        PublicKey k = cache.get(serial);
        if (k == null && allowDownload) {
            synchronized (cache) {
                k = cache.get(serial);
                if (k == null) {
                    Resp r = call(cfg, "GET", "/v3/certificates", "", true);
                    if (r.ok()) {
                        cache.putAll(parseCertificates(cfg, r.body()));
                    }
                    k = cache.get(serial);
                }
            }
        }
        return k;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, PublicKey> parseCertificates(WechatPayV3Config cfg, String body) {
        Map<String, PublicKey> out = new HashMap<>();
        Object data = JsonUtils.parseMap(body).get("data");
        if (!(data instanceof List<?> list)) {
            return out;
        }
        for (Object o : list) {
            Map<String, Object> item = (Map<String, Object>) o;
            Map<String, Object> enc = (Map<String, Object>) item.get("encrypt_certificate");
            if (enc == null) {
                continue;
            }
            String pem = WechatPayV3Support.aesGcmDecrypt(cfg.apiV3Key(), str(enc, "nonce"), str(enc, "associated_data"),
                    str(enc, "ciphertext"));
            out.put(str(item, "serial_no"), WechatPayV3Support.loadCertificatePublicKey(pem));
        }
        return out;
    }

    private static void throwIfUnknown(Resp r) {
        if (r.status() >= 500 || r.code() == null || UNKNOWN_CODES.contains(r.code())) {
            throw channelError(r);
        }
    }

    private static ServiceException channelError(Resp r) {
        return exception(PAY_CHANNEL_ERROR, r.reason());
    }

    private static String header(Map<String, String> headers, String name) {
        return headers.entrySet().stream().filter(e -> e.getKey().equalsIgnoreCase(name)).map(Map.Entry::getValue)
                .findFirst().orElse(null);
    }

    private static String str(Map<String, Object> m, String key) {
        Object v = m == null ? null : m.get(key);
        return v == null ? null : String.valueOf(v);
    }

    @SuppressWarnings("unchecked")
    private static long amountTotal(Map<String, Object> m) {
        Object a = m.get("amount");
        if (a instanceof Map<?, ?> am && am.get("total") instanceof Number n) {
            return n.longValue();
        }
        return 0;
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

}
