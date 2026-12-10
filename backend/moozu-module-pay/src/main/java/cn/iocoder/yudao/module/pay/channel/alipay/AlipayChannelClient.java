package cn.iocoder.yudao.module.pay.channel.alipay;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.module.pay.channel.MoozuChannelModels.*;
import cn.iocoder.yudao.module.pay.channel.MoozuPayChannelClient;
import cn.iocoder.yudao.module.pay.framework.MoozuPayMethods;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import tools.jackson.databind.JsonNode;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.cert.X509Certificate;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.pay.enums.MoozuPayErrorCodes.*;

/**
 * 支付宝服务商（ISV）真实通道：按开放平台公开文档直接调用网关（JDK HttpClient + 自行 RSA2 签名，不引入官方 SDK：
 * 官方 alipay-sdk-java 依赖 fastjson / commons-logging 等且体积大，这里用到的只有签名、表单 POST 与验签）。
 * <ul>
 *     <li>主扫 NATIVE：alipay.trade.precreate（当面付扫码，返回二维码串）</li>
 *     <li>被扫 MICROPAY：alipay.trade.pay（条码支付）；10003 / 20000 结果未知时按间隔轮询 alipay.trade.query，
 *     到时仍未付则 alipay.trade.cancel 撤销（已付会被支付宝原路退回）</li>
 *     <li>小程序 / JSAPI：alipay.trade.create（product_code=JSAPI_PAY，op_app_id + buyer_open_id / buyer_id），返回 tradeNO 给前端调起</li>
 *     <li>查询 alipay.trade.query、关单 alipay.trade.close、退款 alipay.trade.refund、退款查询 alipay.trade.fastpay.refund.query、
 *     分账 alipay.trade.order.settle、对账单 alipay.data.dataservice.bill.downloadurl.query（zip 内 GBK CSV 业务明细）</li>
 *     <li>异步通知：form 参数 RSA2 验签 + 校验 app_id、seller_id（= 子商户 PID）</li>
 * </ul>
 * 服务商代调用：子商户凭据的 secret 即商户授权令牌 app_auth_token（加密落库，解密后只在内存里用，不打日志）。
 * 金额：本地分（long）⇄ 支付宝元（两位小数字符串），只用 BigDecimal 换算；只支持人民币。
 */
@Slf4j
public class AlipayChannelClient implements MoozuPayChannelClient, Ordered {

    private static final ZoneId ALIPAY_ZONE = ZoneId.of("Asia/Shanghai");
    private static final DateTimeFormatter TS = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final Pattern ALIPAY_UID = Pattern.compile("^2088\\d{12}$");

    private final AlipayProperties props;
    private final PrivateKey appPrivateKey;
    private final PublicKey alipayPublicKey;
    private final String appCertSn;
    private final String alipayCertSn;
    private final String rootCertSn;
    private final HttpClient http;

    public AlipayChannelClient(AlipayProperties props) {
        this.props = props;
        if (StrUtil.isBlank(props.getAppId())) {
            throw new IllegalStateException("moozu.pay.alipay.mode=REAL 但未配置 app-id");
        }
        this.appPrivateKey = AlipaySigner.loadPrivateKey(read(props.getPrivateKey(), props.getPrivateKeyPath(), "private-key"));
        if (AlipayProperties.SIGN_CERT.equals(props.getSignMode())) {
            X509Certificate appCert = AlipaySigner.loadCertificates(read(null, props.getAppCertPath(), "app-cert-path")).get(0);
            X509Certificate alipayCert = AlipaySigner.loadCertificates(read(null, props.getAlipayCertPath(), "alipay-cert-path")).get(0);
            this.appCertSn = AlipaySigner.certSn(appCert);
            this.alipayCertSn = AlipaySigner.certSn(alipayCert);
            this.rootCertSn = AlipaySigner.rootCertSn(AlipaySigner.loadCertificates(
                    read(null, props.getAlipayRootCertPath(), "alipay-root-cert-path")));
            this.alipayPublicKey = alipayCert.getPublicKey();
        } else if (AlipayProperties.SIGN_PUBLIC_KEY.equals(props.getSignMode())) {
            this.appCertSn = null;
            this.alipayCertSn = null;
            this.rootCertSn = null;
            this.alipayPublicKey = AlipaySigner.loadPublicKey(
                    read(props.getAlipayPublicKey(), props.getAlipayPublicKeyPath(), "alipay-public-key"));
        } else {
            throw new IllegalStateException("moozu.pay.alipay.sign-mode 只能是 PUBLIC_KEY 或 CERT");
        }
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(props.getTimeoutMillis())).build();
    }

    private static String read(String inline, String path, String name) {
        if (StrUtil.isNotBlank(inline)) {
            return inline;
        }
        if (StrUtil.isBlank(path)) {
            throw new IllegalStateException("moozu.pay.alipay." + name + " 未配置");
        }
        try {
            return Files.readString(Path.of(path), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("读取 moozu.pay.alipay." + name + " 文件失败：" + path);
        }
    }

    @Override
    public int getOrder() {
        // 与模拟通道同时加载时（本地联调），真实通道优先
        return Ordered.HIGHEST_PRECEDENCE;
    }

    @Override
    public String channel() {
        return MoozuPayMethods.ALIPAY;
    }

    // ==================== 网关调用 ====================

    /** 网关响应（已验签）：code 10000 成功 / 10003 等待用户付款 / 20000 服务不可用（结果未知）/ 40004 业务失败 / 4000x 调用错误 */
    record Resp(String code, String msg, String subCode, String subMsg, JsonNode node) {
        boolean ok() {
            return "10000".equals(code);
        }

        String text(String field) {
            JsonNode n = node.get(field);
            return n == null || n.isNull() ? null : n.asString();
        }

        boolean unknown() {
            return "20000".equals(code) || "ACQ.SYSTEM_ERROR".equals(subCode) || "aop.ACQ.SYSTEM_ERROR".equals(subCode);
        }
    }

    Resp call(String method, MerchantCredential merchant, Map<String, Object> biz, String notifyUrl) {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("app_id", props.getAppId());
        params.put("method", method);
        params.put("format", "JSON");
        params.put("charset", "utf-8");
        params.put("sign_type", "RSA2");
        params.put("timestamp", ZonedDateTime.now(ALIPAY_ZONE).format(TS));
        params.put("version", "1.0");
        if (StrUtil.isNotBlank(notifyUrl)) {
            params.put("notify_url", notifyUrl);
        }
        if (merchant != null && StrUtil.isNotBlank(merchant.secret())) {
            params.put("app_auth_token", merchant.secret());
        }
        if (appCertSn != null) {
            params.put("app_cert_sn", appCertSn);
            params.put("alipay_root_cert_sn", rootCertSn);
        }
        params.put("biz_content", JsonUtils.toJsonString(biz));
        params.put("sign", AlipaySigner.sign(appPrivateKey, AlipaySigner.signContent(params, Set.of("sign"))));
        StringBuilder form = new StringBuilder();
        params.forEach((k, v) -> {
            if (!form.isEmpty()) {
                form.append('&');
            }
            form.append(URLEncoder.encode(k, StandardCharsets.UTF_8)).append('=').append(URLEncoder.encode(v, StandardCharsets.UTF_8));
        });
        HttpRequest request = HttpRequest.newBuilder(URI.create(props.getGatewayUrl() + "?charset=utf-8"))
                .timeout(Duration.ofMillis(props.getTimeoutMillis()))
                .header("Content-Type", "application/x-www-form-urlencoded;charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(form.toString(), StandardCharsets.UTF_8))
                .build();
        String body = new String(send(request, method), StandardCharsets.UTF_8);
        return parseResponse(method, body);
    }

    private byte[] send(HttpRequest request, String what) {
        HttpResponse<byte[]> resp;
        try {
            resp = http.send(request, HttpResponse.BodyHandlers.ofByteArray());
        } catch (HttpTimeoutException e) {
            throw exception(PAY_CHANNEL_ERROR, "支付宝请求超时（" + what + "）");
        } catch (IOException e) {
            throw exception(PAY_CHANNEL_ERROR, "支付宝网络错误（" + what + "）：" + e.getClass().getSimpleName());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw exception(PAY_CHANNEL_ERROR, "支付宝请求被中断（" + what + "）");
        }
        if (resp.statusCode() != 200) {
            throw exception(PAY_CHANNEL_ERROR, "支付宝 HTTP " + resp.statusCode() + "（" + what + "）");
        }
        return resp.body();
    }

    Resp parseResponse(String method, String body) {
        String raw = AlipaySigner.extractNode(body, method.replace('.', '_') + "_response");
        if (raw == null) {
            raw = AlipaySigner.extractNode(body, "error_response");
        }
        if (raw == null) {
            throw exception(PAY_CHANNEL_ERROR, "支付宝响应格式不正确（" + method + "）");
        }
        JsonNode root = JsonUtils.parseTree(body);
        JsonNode node = JsonUtils.parseTree(raw);
        String code = node.has("code") ? node.get("code").asString() : null;
        String sign = root.has("sign") ? root.get("sign").asString() : null;
        if (StrUtil.isNotBlank(sign)) {
            if (!AlipaySigner.verify(alipayPublicKey, raw, sign)) {
                throw exception(PAY_CHANNEL_ERROR, "支付宝响应验签失败（" + method + "）");
            }
        } else if (!"40001".equals(code) && !"40002".equals(code) && !"40006".equals(code)) {
            // 只有网关层的调用错误（缺参数 / 非法参数 / 权限不足）可能不签名；其余一律要求签名
            throw exception(PAY_CHANNEL_ERROR, "支付宝响应未签名（" + method + "）");
        }
        if (alipayCertSn != null && root.has("alipay_cert_sn") && !alipayCertSn.equals(root.get("alipay_cert_sn").asString())) {
            throw exception(PAY_CHANNEL_ERROR, "支付宝公钥证书已更换（alipay_cert_sn 不符），请下载新证书并更新配置");
        }
        Resp r = new Resp(code, text(node, "msg"), text(node, "sub_code"), text(node, "sub_msg"), node);
        if (!r.ok() && !"10003".equals(code)) {
            log.info("[alipay] {} 返回 code={} sub_code={} sub_msg={}", method, code, r.subCode(), r.subMsg());
        }
        return r;
    }

    private static String text(JsonNode node, String field) {
        JsonNode n = node.get(field);
        return n == null || n.isNull() ? null : n.asString();
    }

    /** 常见错误码的中文说明（给收银员看） */
    static String describe(Resp r) {
        String hint = r.subCode() == null ? null : switch (r.subCode()) {
            case "isv.invalid-app-auth-token", "aop.invalid-app-auth-token", "isv.app-auth-token-time-out",
                 "aop.app-auth-token-time-out", "isv.invalid-auth-relations" -> "商户授权令牌无效或已过期，请商户重新授权";
            case "isv.invalid-signature", "isv.invalid-sign" -> "签名错误，请核对应用私钥与支付宝公钥 / 证书";
            case "isv.invalid-app-id", "isv.app-unonline" -> "应用 ID 无效或应用未上线";
            case "ACQ.ACCESS_FORBIDDEN", "isv.insufficient-isv-permissions" -> "商户未签约该产品或无权限";
            case "ACQ.PAYMENT_AUTH_CODE_INVALID", "ACQ.AUTH_CODE_INVALID" -> "付款码无效，请顾客刷新付款码";
            case "ACQ.BUYER_BALANCE_NOT_ENOUGH", "ACQ.BUYER_BANKCARD_BALANCE_NOT_ENOUGH" -> "顾客余额不足";
            case "ACQ.BUYER_PAYMENT_AMOUNT_DAY_LIMIT_ERROR", "ACQ.BUYER_PAYMENT_AMOUNT_MONTH_LIMIT_ERROR" -> "顾客付款超限额";
            case "ACQ.TRADE_HAS_SUCCESS" -> "交易已支付";
            case "ACQ.TRADE_HAS_CLOSE" -> "交易已关闭";
            case "ACQ.TRADE_NOT_EXIST" -> "交易不存在";
            case "ACQ.TRADE_STATUS_ERROR" -> "交易状态不允许该操作";
            case "ACQ.SELLER_BALANCE_NOT_ENOUGH" -> "商户支付宝余额不足，不能退款";
            case "ACQ.REFUND_AMT_NOT_EQUAL_TOTAL" -> "退款金额与原退款请求不一致";
            case "ACQ.CONTEXT_INCONSISTENT" -> "参数与原交易不一致（同一单号金额 / 商户不同）";
            case "ACQ.TOTAL_FEE_EXCEED" -> "金额超出限制";
            case "ACQ.SYSTEM_ERROR" -> "支付宝系统繁忙";
            default -> null;
        };
        String detail = StrUtil.blankToDefault(r.subCode(), r.code()) + " " + StrUtil.blankToDefault(r.subMsg(), StrUtil.nullToEmpty(r.msg()));
        return hint == null ? "支付宝 " + detail.trim() : hint + "（支付宝 " + detail.trim() + "）";
    }

    private static ServiceException channelError(Resp r) {
        return exception(PAY_CHANNEL_ERROR, describe(r));
    }

    // ==================== 金额 ====================

    static String yuan(long fen) {
        return BigDecimal.valueOf(fen, 2).toPlainString();
    }

    static long fen(String yuan) {
        if (StrUtil.isBlank(yuan)) {
            return 0;
        }
        return new BigDecimal(yuan.trim()).movePointRight(2).longValueExact();
    }

    private static void requireCny(String currency) {
        if (currency != null && !"CNY".equalsIgnoreCase(currency)) {
            throw exception(PAY_CHANNEL_ERROR, "支付宝当面付只支持人民币，当前币种 " + currency);
        }
    }

    private Map<String, Object> tradeBiz(CreateRequest req) {
        Map<String, Object> biz = new LinkedHashMap<>();
        biz.put("out_trade_no", req.orderNo());
        biz.put("total_amount", yuan(req.amount()));
        biz.put("subject", StrUtil.maxLength(StrUtil.blankToDefault(req.description(), "消费"), 120));
        if (StrUtil.isNotBlank(props.getSysServiceProviderId())) {
            biz.put("extend_params", Map.of("sys_service_provider_id", props.getSysServiceProviderId()));
        }
        return biz;
    }

    // ==================== 下单 ====================

    @Override
    public CreateResult create(MerchantCredential merchant, CreateRequest req) {
        requireCny(req.currency());
        if ("NATIVE".equals(req.payMode())) {
            Map<String, Object> biz = tradeBiz(req);
            biz.put("timeout_express", props.getQrTimeoutExpress());
            Resp r = call("alipay.trade.precreate", merchant, biz, req.notifyUrl());
            if (r.ok()) {
                return new CreateResult("PAYING", null, r.text("qr_code"), null);
            }
            if (r.unknown()) {
                throw channelError(r);
            }
            // 预下单失败不会扣款：直接失败
            return new CreateResult("FAILED", null, null, describe(r));
        }
        if ("MICROPAY".equals(req.payMode())) {
            return micropay(merchant, req);
        }
        throw exception(PAY_MODE_INVALID, req.payMode() + "@ALIPAY");
    }

    private CreateResult micropay(MerchantCredential merchant, CreateRequest req) {
        Map<String, Object> biz = tradeBiz(req);
        biz.put("scene", "bar_code");
        biz.put("auth_code", req.authCode());
        biz.put("product_code", "FACE_TO_FACE_PAYMENT");
        Resp r = null;
        try {
            r = call("alipay.trade.pay", merchant, biz, req.notifyUrl());
        } catch (ServiceException e) {
            // 超时 / 网络：结果未知，走轮询
            log.warn("[alipay] 条码支付结果未知，开始轮询 order={}：{}", req.orderNo(), e.getMessage());
        }
        if (r != null && r.ok()) {
            return new CreateResult("SUCCESS", r.text("trade_no"), null, null);
        }
        if (r != null && !"10003".equals(r.code()) && !r.unknown()) {
            return new CreateResult("FAILED", r.text("trade_no"), null, describe(r));
        }
        // 10003 等待顾客输密码 / 20000 / 超时：轮询
        for (int i = 0; i < props.getMicropayPollTimes(); i++) {
            sleep(props.getMicropayPollIntervalMillis());
            QueryResult q;
            try {
                q = query(merchant, req.orderNo());
            } catch (ServiceException e) {
                continue;
            }
            switch (q.status()) {
                case "SUCCESS":
                    return new CreateResult("SUCCESS", q.channelTradeNo(), null, null);
                case "CLOSED":
                case "FAILED":
                    return new CreateResult("FAILED", q.channelTradeNo(), null, "交易已关闭");
                default:
                    // PAYING / NOT_FOUND：继续等
            }
        }
        String action = cancel(merchant, req.orderNo());
        return new CreateResult("FAILED", null, null, "refund".equals(action)
                ? "顾客未在规定时间内确认，已撤销（已扣款原路退回）" : "顾客未在规定时间内完成支付，已撤销");
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw exception(PAY_CHANNEL_ERROR, "等待支付宝支付结果被中断");
        }
    }

    /** 撤销（被扫超时 / 结果未知）：retry_flag=Y 或系统错误时重试，最多 3 次；仍失败抛异常（订单保持支付中，由查询收尾） */
    String cancel(MerchantCredential merchant, String orderNo) {
        Resp last = null;
        for (int i = 0; i < 3; i++) {
            Resp r;
            try {
                r = call("alipay.trade.cancel", merchant, Map.of("out_trade_no", orderNo), null);
            } catch (ServiceException e) {
                continue;
            }
            last = r;
            if (r.ok() && !"Y".equals(r.text("retry_flag"))) {
                return StrUtil.nullToEmpty(r.text("action"));
            }
            if ("ACQ.TRADE_NOT_EXIST".equals(r.subCode())) {
                return "close";
            }
            if (!r.ok() && !r.unknown() && !"Y".equals(r.text("retry_flag"))) {
                throw channelError(r);
            }
        }
        throw last == null ? exception(PAY_CHANNEL_ERROR, "支付宝撤销失败（网络）") : channelError(last);
    }

    @Override
    public JsapiResult createJsapi(MerchantCredential merchant, CreateRequest req, String payerAppId, String payerOpenId) {
        requireCny(req.currency());
        Map<String, Object> biz = tradeBiz(req);
        biz.put("product_code", "JSAPI_PAY");
        if (StrUtil.isNotBlank(payerAppId)) {
            biz.put("op_app_id", payerAppId);
        }
        if (payerOpenId != null && ALIPAY_UID.matcher(payerOpenId).matches()) {
            biz.put("buyer_id", payerOpenId);
        } else {
            biz.put("buyer_open_id", payerOpenId);
        }
        Resp r = call("alipay.trade.create", merchant, biz, req.notifyUrl());
        if (r.ok()) {
            String tradeNo = r.text("trade_no");
            Map<String, String> params = new LinkedHashMap<>();
            params.put("tradeNO", tradeNo); // my.tradePay({ tradeNO })
            params.put("outTradeNo", req.orderNo());
            return new JsapiResult("PAYING", tradeNo, params, null);
        }
        if (r.unknown()) {
            throw channelError(r);
        }
        return new JsapiResult("FAILED", null, null, describe(r));
    }

    // ==================== 回调 ====================

    @Override
    public String peekOrderNo(String body) {
        return AlipaySigner.parseForm(body).get("out_trade_no");
    }

    @Override
    public NotifyResult verifyNotify(MerchantCredential merchant, Map<String, String> headers, String body) {
        Map<String, String> p = AlipaySigner.parseForm(body);
        if (!AlipaySigner.verifyNotify(alipayPublicKey, p)) {
            throw exception(PAY_NOTIFY_BAD_SIGN);
        }
        // 验签通过后再核对归属：本服务商应用、本子商户（PID）
        if (!props.getAppId().equals(p.get("app_id"))) {
            throw exception(PAY_NOTIFY_BAD_SIGN);
        }
        String sellerId = p.get("seller_id");
        if (merchant != null && merchant.subMchId() != null && ALIPAY_UID.matcher(merchant.subMchId()).matches()
                && StrUtil.isNotBlank(sellerId) && !merchant.subMchId().equals(sellerId)) {
            throw exception(PAY_NOTIFY_BAD_SIGN);
        }
        String status = switch (StrUtil.nullToEmpty(p.get("trade_status"))) {
            case "TRADE_SUCCESS", "TRADE_FINISHED" -> "SUCCESS";
            case "TRADE_CLOSED" -> "CLOSED";
            default -> StrUtil.blankToDefault(p.get("trade_status"), "UNKNOWN");
        };
        return new NotifyResult(p.get("out_trade_no"), p.get("trade_no"), status, fen(p.get("total_amount")));
    }

    @Override
    public String notifyAck() {
        return "success";
    }

    // ==================== 查询 / 关单 ====================

    @Override
    public QueryResult query(MerchantCredential merchant, String orderNo) {
        Resp r = call("alipay.trade.query", merchant, Map.of("out_trade_no", orderNo), null);
        if (r.ok()) {
            String status = switch (StrUtil.nullToEmpty(r.text("trade_status"))) {
                case "TRADE_SUCCESS", "TRADE_FINISHED" -> "SUCCESS";
                case "TRADE_CLOSED" -> "CLOSED";
                default -> "PAYING"; // WAIT_BUYER_PAY
            };
            return new QueryResult(status, r.text("trade_no"), fen(r.text("total_amount")));
        }
        if ("ACQ.TRADE_NOT_EXIST".equals(r.subCode())) {
            // 主扫：顾客还没扫码时支付宝侧没有交易
            return new QueryResult("NOT_FOUND", null, 0);
        }
        throw channelError(r);
    }

    @Override
    public boolean close(MerchantCredential merchant, String orderNo) {
        Resp r = call("alipay.trade.close", merchant, Map.of("out_trade_no", orderNo), null);
        if (r.ok() || "ACQ.TRADE_NOT_EXIST".equals(r.subCode())) {
            return true;
        }
        if ("ACQ.TRADE_STATUS_ERROR".equals(r.subCode()) || "ACQ.TRADE_HAS_SUCCESS".equals(r.subCode())) {
            // 已支付（或已关闭）：以查询为准
            return !"SUCCESS".equals(query(merchant, orderNo).status());
        }
        throw channelError(r);
    }

    // ==================== 退款 ====================

    @Override
    public RefundResult refund(MerchantCredential merchant, RefundRequest req) {
        Map<String, Object> biz = new LinkedHashMap<>();
        biz.put("out_trade_no", req.orderNo());
        biz.put("refund_amount", yuan(req.refundAmount()));
        biz.put("out_request_no", req.refundNo());
        if (StrUtil.isNotBlank(req.reason())) {
            biz.put("refund_reason", StrUtil.maxLength(req.reason(), 200));
        }
        Resp r = call("alipay.trade.refund", merchant, biz, null);
        if (r.ok()) {
            if ("Y".equals(r.text("fund_change"))) {
                return new RefundResult("SUCCESS", r.text("trade_no"), null);
            }
            // fund_change=N：重复请求（之前已退）或未退成，以退款查询为准
            return queryRefund(merchant, req.orderNo(), req.refundNo());
        }
        if (r.unknown()) {
            return new RefundResult("PROCESSING", null, describe(r));
        }
        return new RefundResult("FAILED", null, describe(r));
    }

    @Override
    public RefundResult queryRefund(MerchantCredential merchant, String orderNo, String refundNo) {
        Map<String, Object> biz = new LinkedHashMap<>();
        biz.put("out_trade_no", orderNo);
        biz.put("out_request_no", refundNo);
        biz.put("query_options", List.of("gmt_refund_pay"));
        Resp r = call("alipay.trade.fastpay.refund.query", merchant, biz, null);
        if (r.ok()) {
            String st = r.text("refund_status");
            if ("REFUND_SUCCESS".equals(st) || (StrUtil.isBlank(st) && StrUtil.isNotBlank(r.text("refund_amount")))) {
                return new RefundResult("SUCCESS", r.text("trade_no"), null);
            }
            // 官方说明：查不到退款数据 = 未退款成功，可用同一退款单号重试
            return new RefundResult("FAILED", null, "支付宝未查到该笔退款");
        }
        if (r.unknown()) {
            return new RefundResult("PROCESSING", null, describe(r));
        }
        if ("ACQ.TRADE_NOT_EXIST".equals(r.subCode())) {
            return new RefundResult("FAILED", null, describe(r));
        }
        throw channelError(r);
    }

    // ==================== 分账 ====================

    @Override
    public void profitShare(MerchantCredential merchant, String orderNo, String shareNo, List<ProfitShareReceiver> receivers) {
        QueryResult q = query(merchant, orderNo);
        if (!"SUCCESS".equals(q.status())) {
            throw exception(PAY_CHANNEL_ERROR, "支付宝交易未成功，不能分账");
        }
        List<Map<String, Object>> royalty = new ArrayList<>();
        for (ProfitShareReceiver rc : receivers) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("royalty_type", "transfer");
            m.put("trans_in_type", ALIPAY_UID.matcher(rc.account()).matches() ? "userId" : "loginName");
            m.put("trans_in", rc.account());
            m.put("amount", yuan(rc.amount()));
            m.put("desc", StrUtil.maxLength(StrUtil.blankToDefault(rc.description(), "分账"), 100));
            royalty.add(m);
        }
        Map<String, Object> biz = new LinkedHashMap<>();
        biz.put("out_request_no", shareNo);
        biz.put("trade_no", q.channelTradeNo());
        biz.put("royalty_parameters", royalty);
        Resp r = call("alipay.trade.order.settle", merchant, biz, null);
        if (!r.ok()) {
            throw channelError(r);
        }
    }

    @Override
    public void profitShareReturn(MerchantCredential merchant, String orderNo, String shareNo, long amount) {
        // 支付宝没有独立的"分账回退"：需要在退款请求里带 refund_royalty_parameters 由分账方出资，本期不支持
        throw exception(PAY_CHANNEL_ERROR, "支付宝分账后退款暂不支持自动回退分账，请在支付宝商家后台人工处理");
    }

    // ==================== 对账单 ====================

    @Override
    public List<StatementLine> statement(MerchantCredential merchant, LocalDate date) {
        Map<String, Object> biz = new LinkedHashMap<>();
        biz.put("bill_type", "trade");
        biz.put("bill_date", date.toString());
        Resp r = call("alipay.data.dataservice.bill.downloadurl.query", merchant, biz, null);
        if (!r.ok()) {
            if ("isp.bill_not_exist".equals(r.subCode())) {
                return List.of();
            }
            throw channelError(r);
        }
        String url = r.text("bill_download_url");
        if (StrUtil.isBlank(url)) {
            throw exception(PAY_CHANNEL_ERROR, "支付宝未返回对账单下载地址");
        }
        byte[] zip = send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofMillis(props.getTimeoutMillis() * 3L))
                .GET().build(), "下载对账单");
        return parseBillZip(zip);
    }

    /**
     * 解析支付宝业务明细对账单（zip 内两个 GBK CSV：业务明细、业务明细(汇总)，只读明细）。
     * 交易行 → PAY（商户订单号、支付宝交易号、订单金额）；退款行 → REFUND（商户订单号、退款请求号、退款金额取绝对值）。
     * 注意：支付宝账单按自然日（北京时间）出，与本地"营业日"口径可能差跨零点的单。
     */
    public static List<StatementLine> parseBillZip(byte[] zip) {
        Charset gbk = Charset.forName("GBK");
        List<StatementLine> lines = new ArrayList<>();
        try (ZipInputStream in = new ZipInputStream(new ByteArrayInputStream(zip), gbk)) {
            ZipEntry e;
            while ((e = in.getNextEntry()) != null) {
                String name = e.getName();
                if (e.isDirectory() || name.contains("汇总") || !name.toLowerCase(Locale.ROOT).endsWith(".csv")) {
                    continue;
                }
                parseBillCsv(new String(in.readAllBytes(), gbk), lines);
            }
        } catch (IOException ex) {
            throw exception(PAY_CHANNEL_ERROR, "支付宝对账单解析失败");
        }
        lines.sort(Comparator.comparing(StatementLine::refNo).thenComparing(StatementLine::type));
        return lines;
    }

    static void parseBillCsv(String csv, List<StatementLine> out) {
        int colTrade = -1, colOrder = -1, colType = -1, colAmount = -1, colRefund = -1;
        for (String line : csv.split("\r?\n")) {
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            String[] f = line.split(",", -1);
            for (int i = 0; i < f.length; i++) {
                f[i] = f[i].replace("\t", "").trim();
            }
            if (colTrade < 0) {
                if (f[0].startsWith("支付宝交易号")) {
                    for (int i = 0; i < f.length; i++) {
                        if (f[i].startsWith("支付宝交易号")) colTrade = i;
                        else if (f[i].startsWith("商户订单号")) colOrder = i;
                        else if (f[i].startsWith("业务类型")) colType = i;
                        else if (f[i].startsWith("订单金额")) colAmount = i;
                        else if (f[i].contains("退款批次号")) colRefund = i;
                    }
                }
                continue;
            }
            if (f.length <= Math.max(Math.max(colOrder, colType), colAmount) || colOrder < 0 || colType < 0 || colAmount < 0) {
                continue;
            }
            long amount = Math.abs(fen(f[colAmount]));
            if ("交易".equals(f[colType])) {
                out.add(new StatementLine("PAY", f[colOrder], colTrade >= 0 ? f[colTrade] : null, amount));
            } else if ("退款".equals(f[colType])) {
                out.add(new StatementLine("REFUND", f[colOrder], colRefund >= 0 && colRefund < f.length ? f[colRefund] : null, amount));
            }
        }
    }

}
