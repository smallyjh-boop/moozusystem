package cn.iocoder.yudao.module.pay.channel.alipay;

import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.module.pay.channel.MoozuChannelModels.*;
import cn.iocoder.yudao.module.pay.enums.MoozuPayErrorCodes;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.net.InetSocketAddress;
import java.net.URLEncoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.*;
import java.security.cert.X509Certificate;
import java.time.LocalDate;
import java.util.*;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 支付宝 ISV 通道契约测试：本地 JDK HttpServer 扮演支付宝网关（不联网），本地生成 RSA 密钥对分别作应用密钥与支付宝密钥。
 * 假网关校验请求签名与公共参数，按 method 返回带签名的响应；覆盖下单 / 被扫轮询撤销 / JSAPI / 查询 / 关单 / 退款 / 通知验签 /
 * 对账单 / 错误码映射 / 超时 / 证书模式。
 */
class AlipayChannelClientContractTest {

    static final String APP_ID = "2021000000000001";
    static final String PID = "2088000000000001";
    static final String TOKEN = "202512BB_app_auth_token_secret";
    static final MerchantCredential MERCHANT = new MerchantCredential("ALIPAY", PID, null, TOKEN);

    static KeyPair appKeys;
    static KeyPair alipayKeys;

    HttpServer server;
    String base;
    final List<Map<String, String>> requests = new CopyOnWriteArrayList<>();
    final Map<String, Function<Map<String, Object>, String>> handlers = new HashMap<>();
    volatile long delayMillis;
    volatile boolean tamperResponse;
    volatile String alipayCertSnInResponse;
    volatile PrivateKey responseKey;
    volatile PublicKey requestVerifyKey;
    byte[] billZip;

    @BeforeAll
    static void keys() throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(2048);
        appKeys = g.generateKeyPair();
        alipayKeys = g.generateKeyPair();
    }

    @BeforeEach
    void start() throws Exception {
        responseKey = alipayKeys.getPrivate();
        requestVerifyKey = appKeys.getPublic();
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/gateway.do", ex -> {
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            Map<String, String> p = AlipaySigner.parseForm(body);
            requests.add(p);
            String method = p.get("method");
            String key = method.replace('.', '_') + "_response";
            String resp;
            if (!AlipaySigner.verify(requestVerifyKey, AlipaySigner.signContent(p, Set.of("sign")), p.get("sign"))) {
                resp = "{\"error_response\":{\"code\":\"40002\",\"msg\":\"Invalid Arguments\",\"sub_code\":\"isv.invalid-signature\",\"sub_msg\":\"验签出错\"}}";
            } else {
                Map<String, Object> biz = JsonUtils.parseObject(p.get("biz_content"), Map.class);
                Function<Map<String, Object>, String> h = handlers.get(method);
                String node = h == null ? "{\"code\":\"40004\",\"msg\":\"Business Failed\",\"sub_code\":\"ACQ.SYSTEM_ERROR\",\"sub_msg\":\"未模拟\"}" : h.apply(biz);
                String sign = AlipaySigner.sign(responseKey, tamperResponse ? node + " " : node);
                resp = "{\"" + key + "\":" + node + (alipayCertSnInResponse != null ? ",\"alipay_cert_sn\":\"" + alipayCertSnInResponse + "\"" : "")
                        + ",\"sign\":\"" + sign + "\"}";
            }
            if (delayMillis > 0) {
                try {
                    Thread.sleep(delayMillis);
                } catch (InterruptedException ignored) {
                }
            }
            byte[] out = resp.getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json;charset=utf-8");
            ex.sendResponseHeaders(200, out.length);
            ex.getResponseBody().write(out);
            ex.close();
        });
        server.createContext("/bill.zip", ex -> {
            ex.sendResponseHeaders(200, billZip.length);
            ex.getResponseBody().write(billZip);
            ex.close();
        });
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    AlipayProperties props() {
        AlipayProperties p = new AlipayProperties();
        p.setMode(AlipayProperties.MODE_REAL);
        p.setGatewayUrl(base + "/gateway.do");
        p.setAppId(APP_ID);
        p.setPrivateKey(pem("PRIVATE KEY", appKeys.getPrivate().getEncoded()));
        p.setAlipayPublicKey(Base64.getEncoder().encodeToString(alipayKeys.getPublic().getEncoded()));
        p.setTimeoutMillis(2000);
        p.setMicropayPollIntervalMillis(5);
        p.setMicropayPollTimes(3);
        p.setSysServiceProviderId("2088999999999999");
        return p;
    }

    static String pem(String type, byte[] der) {
        return "-----BEGIN " + type + "-----\n" + Base64.getMimeEncoder(64, "\n".getBytes()).encodeToString(der)
                + "\n-----END " + type + "-----\n";
    }

    static CreateRequest req(String mode, String authCode) {
        return new CreateRequest("MP1001", mode, 1234, "CNY", "账单 1", authCode,
                "https://pay.example.com/admin-api/pay/notify/ALIPAY/1/2", LocalDate.of(2026, 12, 10));
    }

    Map<String, String> lastRequest(String method) {
        for (int i = requests.size() - 1; i >= 0; i--) {
            if (method.equals(requests.get(i).get("method"))) {
                return requests.get(i);
            }
        }
        return fail("没有请求 " + method);
    }

    long count(String method) {
        return requests.stream().filter(r -> method.equals(r.get("method"))).count();
    }

    // ==================== 下单 ====================

    @Test
    void precreateSignsCommonParamsAndReturnsQrCode() {
        handlers.put("alipay.trade.precreate", b -> "{\"code\":\"10000\",\"msg\":\"Success\",\"out_trade_no\":\"MP1001\",\"qr_code\":\"https://qr.alipay.com/bax1\"}");
        CreateResult r = new AlipayChannelClient(props()).create(MERCHANT, req("NATIVE", null));
        assertEquals("PAYING", r.status());
        assertEquals("https://qr.alipay.com/bax1", r.codeUrl());

        Map<String, String> p = lastRequest("alipay.trade.precreate");
        assertEquals(APP_ID, p.get("app_id"));
        assertEquals("RSA2", p.get("sign_type"));
        assertEquals("utf-8", p.get("charset"));
        assertEquals("JSON", p.get("format"));
        assertEquals("1.0", p.get("version"));
        assertEquals(TOKEN, p.get("app_auth_token"), "ISV 代调用必须带商户授权令牌");
        assertEquals("https://pay.example.com/admin-api/pay/notify/ALIPAY/1/2", p.get("notify_url"));
        assertTrue(p.get("timestamp").matches("\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}"));
        assertNull(p.get("app_cert_sn"), "公钥模式不带证书序列号");
        Map<String, Object> biz = JsonUtils.parseObject(p.get("biz_content"), Map.class);
        assertEquals("MP1001", biz.get("out_trade_no"));
        assertEquals("12.34", biz.get("total_amount"), "金额按元两位小数，不经浮点");
        assertEquals("15m", biz.get("timeout_express"));
        assertEquals(Map.of("sys_service_provider_id", "2088999999999999"), biz.get("extend_params"));
    }

    @Test
    void precreateBusinessFailureIsFailedButUnknownThrows() {
        handlers.put("alipay.trade.precreate", b -> "{\"code\":\"40004\",\"msg\":\"Business Failed\",\"sub_code\":\"ACQ.ACCESS_FORBIDDEN\",\"sub_msg\":\"无权限\"}");
        CreateResult r = new AlipayChannelClient(props()).create(MERCHANT, req("NATIVE", null));
        assertEquals("FAILED", r.status());
        assertTrue(r.failReason().contains("未签约") && r.failReason().contains("ACQ.ACCESS_FORBIDDEN"), r.failReason());

        handlers.put("alipay.trade.precreate", b -> "{\"code\":\"20000\",\"msg\":\"Service Currently Unavailable\",\"sub_code\":\"isp.unknow-error\",\"sub_msg\":\"系统繁忙\"}");
        ServiceException e = assertThrows(ServiceException.class, () -> new AlipayChannelClient(props()).create(MERCHANT, req("NATIVE", null)));
        assertEquals(MoozuPayErrorCodes.PAY_CHANNEL_ERROR.getCode(), e.getCode());
    }

    @Test
    void onlyCnyAndKnownModes() {
        AlipayChannelClient c = new AlipayChannelClient(props());
        CreateRequest usd = new CreateRequest("MP1", "NATIVE", 100, "USD", "x", null, null, LocalDate.now());
        assertThrows(ServiceException.class, () -> c.create(MERCHANT, usd));
        ServiceException e = assertThrows(ServiceException.class, () -> c.create(MERCHANT, req("H5", null)));
        assertEquals(MoozuPayErrorCodes.PAY_MODE_INVALID.getCode(), e.getCode());
        assertTrue(requests.isEmpty());
    }

    @Test
    void micropayImmediateSuccess() {
        handlers.put("alipay.trade.pay", b -> "{\"code\":\"10000\",\"msg\":\"Success\",\"trade_no\":\"2026121022001\",\"out_trade_no\":\"MP1001\",\"total_amount\":\"12.34\"}");
        CreateResult r = new AlipayChannelClient(props()).create(MERCHANT, req("MICROPAY", "281234567890123456"));
        assertEquals("SUCCESS", r.status());
        assertEquals("2026121022001", r.channelTradeNo());
        Map<String, Object> biz = JsonUtils.parseObject(lastRequest("alipay.trade.pay").get("biz_content"), Map.class);
        assertEquals("bar_code", biz.get("scene"));
        assertEquals("281234567890123456", biz.get("auth_code"));
        assertEquals("FACE_TO_FACE_PAYMENT", biz.get("product_code"));
    }

    @Test
    void micropayWaitBuyerPayPollsUntilSuccess() {
        handlers.put("alipay.trade.pay", b -> "{\"code\":\"10003\",\"msg\":\"order success pay inprocess\",\"trade_no\":\"T1\"}");
        int[] n = {0};
        handlers.put("alipay.trade.query", b -> ++n[0] < 2
                ? "{\"code\":\"10000\",\"msg\":\"Success\",\"trade_no\":\"T1\",\"trade_status\":\"WAIT_BUYER_PAY\",\"total_amount\":\"12.34\"}"
                : "{\"code\":\"10000\",\"msg\":\"Success\",\"trade_no\":\"T1\",\"trade_status\":\"TRADE_SUCCESS\",\"total_amount\":\"12.34\"}");
        CreateResult r = new AlipayChannelClient(props()).create(MERCHANT, req("MICROPAY", "28123"));
        assertEquals("SUCCESS", r.status());
        assertEquals(2, count("alipay.trade.query"));
        assertEquals(0, count("alipay.trade.cancel"));
    }

    @Test
    void micropayStillWaitingIsCancelled() {
        handlers.put("alipay.trade.pay", b -> "{\"code\":\"10003\",\"msg\":\"order success pay inprocess\"}");
        handlers.put("alipay.trade.query", b -> "{\"code\":\"10000\",\"msg\":\"Success\",\"trade_no\":\"T1\",\"trade_status\":\"WAIT_BUYER_PAY\",\"total_amount\":\"12.34\"}");
        handlers.put("alipay.trade.cancel", b -> "{\"code\":\"10000\",\"msg\":\"Success\",\"retry_flag\":\"N\",\"action\":\"close\"}");
        CreateResult r = new AlipayChannelClient(props()).create(MERCHANT, req("MICROPAY", "28123"));
        assertEquals("FAILED", r.status());
        assertTrue(r.failReason().contains("已撤销"));
        assertEquals(3, count("alipay.trade.query"));
        assertEquals(1, count("alipay.trade.cancel"));
    }

    @Test
    void micropayTimeoutThenCancelFailureKeepsPaying() {
        delayMillis = 0;
        handlers.put("alipay.trade.pay", b -> "{\"code\":\"20000\",\"msg\":\"Service Currently Unavailable\",\"sub_code\":\"isp.unknow-error\"}");
        handlers.put("alipay.trade.query", b -> "{\"code\":\"40004\",\"msg\":\"Business Failed\",\"sub_code\":\"ACQ.TRADE_NOT_EXIST\",\"sub_msg\":\"交易不存在\"}");
        handlers.put("alipay.trade.cancel", b -> "{\"code\":\"10000\",\"msg\":\"Success\",\"retry_flag\":\"Y\"}");
        // 撤销一直要求重试：抛通道异常（收银端保持支付中，由查询补单收尾），不能当失败
        ServiceException e = assertThrows(ServiceException.class,
                () -> new AlipayChannelClient(props()).create(MERCHANT, req("MICROPAY", "28123")));
        assertEquals(MoozuPayErrorCodes.PAY_CHANNEL_ERROR.getCode(), e.getCode());
        assertEquals(3, count("alipay.trade.cancel"));
    }

    @Test
    void micropayBusinessErrorMapsToChineseReason() {
        handlers.put("alipay.trade.pay", b -> "{\"code\":\"40004\",\"msg\":\"Business Failed\",\"sub_code\":\"ACQ.PAYMENT_AUTH_CODE_INVALID\",\"sub_msg\":\"支付失败，获取顾客账户信息失败\"}");
        CreateResult r = new AlipayChannelClient(props()).create(MERCHANT, req("MICROPAY", "28123"));
        assertEquals("FAILED", r.status());
        assertTrue(r.failReason().startsWith("付款码无效"), r.failReason());
        assertEquals(0, count("alipay.trade.query"));
    }

    @Test
    void jsapiCreateReturnsTradeNo() {
        handlers.put("alipay.trade.create", b -> "{\"code\":\"10000\",\"msg\":\"Success\",\"out_trade_no\":\"MP1001\",\"trade_no\":\"2026121022009\"}");
        AlipayChannelClient c = new AlipayChannelClient(props());
        JsapiResult r = c.createJsapi(MERCHANT, req("JSAPI", null), "2021000000000099", "074a1CcTG1LelxKe4xQC0zgNdId0nxi95b5lsNpazWYoCo5");
        assertEquals("PAYING", r.status());
        assertEquals("2026121022009", r.payParams().get("tradeNO"));
        Map<String, Object> biz = JsonUtils.parseObject(lastRequest("alipay.trade.create").get("biz_content"), Map.class);
        assertEquals("JSAPI_PAY", biz.get("product_code"));
        assertEquals("2021000000000099", biz.get("op_app_id"));
        assertNotNull(biz.get("buyer_open_id"));
        assertNull(biz.get("buyer_id"));

        c.createJsapi(MERCHANT, req("JSAPI", null), null, "2088123412341234");
        biz = JsonUtils.parseObject(lastRequest("alipay.trade.create").get("biz_content"), Map.class);
        assertEquals("2088123412341234", biz.get("buyer_id"), "2088 开头的是 user_id");
    }

    // ==================== 查询 / 关单 ====================

    @Test
    void queryAndClose() {
        AlipayChannelClient c = new AlipayChannelClient(props());
        handlers.put("alipay.trade.query", b -> "{\"code\":\"40004\",\"msg\":\"Business Failed\",\"sub_code\":\"ACQ.TRADE_NOT_EXIST\",\"sub_msg\":\"交易不存在\"}");
        assertEquals("NOT_FOUND", c.query(MERCHANT, "MP1001").status());
        handlers.put("alipay.trade.query", b -> "{\"code\":\"10000\",\"msg\":\"Success\",\"trade_no\":\"T9\",\"trade_status\":\"TRADE_SUCCESS\",\"total_amount\":\"0.01\"}");
        QueryResult q = c.query(MERCHANT, "MP1001");
        assertEquals(new QueryResult("SUCCESS", "T9", 1), q);
        handlers.put("alipay.trade.query", b -> "{\"code\":\"10000\",\"msg\":\"Success\",\"trade_no\":\"T9\",\"trade_status\":\"TRADE_CLOSED\",\"total_amount\":\"0.01\"}");
        assertEquals("CLOSED", c.query(MERCHANT, "MP1001").status());

        handlers.put("alipay.trade.close", b -> "{\"code\":\"10000\",\"msg\":\"Success\"}");
        assertTrue(c.close(MERCHANT, "MP1001"));
        handlers.put("alipay.trade.close", b -> "{\"code\":\"40004\",\"msg\":\"Business Failed\",\"sub_code\":\"ACQ.TRADE_NOT_EXIST\"}");
        assertTrue(c.close(MERCHANT, "MP1001"), "顾客没扫码，支付宝侧无交易，视为已关");
        handlers.put("alipay.trade.close", b -> "{\"code\":\"40004\",\"msg\":\"Business Failed\",\"sub_code\":\"ACQ.TRADE_STATUS_ERROR\"}");
        handlers.put("alipay.trade.query", b -> "{\"code\":\"10000\",\"msg\":\"Success\",\"trade_no\":\"T9\",\"trade_status\":\"TRADE_SUCCESS\",\"total_amount\":\"0.01\"}");
        assertFalse(c.close(MERCHANT, "MP1001"), "已支付不能关单，调用方按支付成功处理");
    }

    // ==================== 退款 ====================

    @Test
    void refundOutcomes() {
        AlipayChannelClient c = new AlipayChannelClient(props());
        RefundRequest rr = new RefundRequest("MP1001", "RF1", 500, 1234, "顾客要求");
        handlers.put("alipay.trade.refund", b -> "{\"code\":\"10000\",\"msg\":\"Success\",\"trade_no\":\"T1\",\"fund_change\":\"Y\",\"refund_fee\":\"5.00\"}");
        assertEquals("SUCCESS", c.refund(MERCHANT, rr).status());
        Map<String, Object> biz = JsonUtils.parseObject(lastRequest("alipay.trade.refund").get("biz_content"), Map.class);
        assertEquals("5.00", biz.get("refund_amount"));
        assertEquals("RF1", biz.get("out_request_no"), "退款请求号 = 本地退款单号（幂等）");

        // 重复请求：fund_change=N → 以退款查询为准
        handlers.put("alipay.trade.refund", b -> "{\"code\":\"10000\",\"msg\":\"Success\",\"trade_no\":\"T1\",\"fund_change\":\"N\"}");
        handlers.put("alipay.trade.fastpay.refund.query", b -> "{\"code\":\"10000\",\"msg\":\"Success\",\"trade_no\":\"T1\",\"out_request_no\":\"RF1\",\"refund_amount\":\"5.00\",\"refund_status\":\"REFUND_SUCCESS\"}");
        assertEquals("SUCCESS", c.refund(MERCHANT, rr).status());
        Map<String, Object> q = JsonUtils.parseObject(lastRequest("alipay.trade.fastpay.refund.query").get("biz_content"), Map.class);
        assertEquals("RF1", q.get("out_request_no"));

        handlers.put("alipay.trade.fastpay.refund.query", b -> "{\"code\":\"10000\",\"msg\":\"Success\"}");
        assertEquals("FAILED", c.queryRefund(MERCHANT, "MP1001", "RF1").status(), "查不到 = 未退成，可用同一单号重试");

        handlers.put("alipay.trade.refund", b -> "{\"code\":\"20000\",\"msg\":\"Service Currently Unavailable\",\"sub_code\":\"aop.ACQ.SYSTEM_ERROR\"}");
        assertEquals("PROCESSING", c.refund(MERCHANT, rr).status());

        handlers.put("alipay.trade.refund", b -> "{\"code\":\"40004\",\"msg\":\"Business Failed\",\"sub_code\":\"ACQ.SELLER_BALANCE_NOT_ENOUGH\",\"sub_msg\":\"卖家余额不足\"}");
        RefundResult f = c.refund(MERCHANT, rr);
        assertEquals("FAILED", f.status());
        assertTrue(f.failReason().contains("余额不足"));
    }

    @Test
    void profitShareSettlesAndReturnIsUnsupported() {
        AlipayChannelClient c = new AlipayChannelClient(props());
        handlers.put("alipay.trade.query", b -> "{\"code\":\"10000\",\"msg\":\"Success\",\"trade_no\":\"T9\",\"trade_status\":\"TRADE_SUCCESS\",\"total_amount\":\"100.00\"}");
        handlers.put("alipay.trade.order.settle", b -> "{\"code\":\"10000\",\"msg\":\"Success\",\"trade_no\":\"T9\"}");
        c.profitShare(MERCHANT, "MP1001", "PS1", List.of(new ProfitShareReceiver("2088111122223333", 300, "代理商分成")));
        Map<String, Object> biz = JsonUtils.parseObject(lastRequest("alipay.trade.order.settle").get("biz_content"), Map.class);
        assertEquals("T9", biz.get("trade_no"));
        assertEquals("PS1", biz.get("out_request_no"));
        Map<?, ?> royalty = (Map<?, ?>) ((List<?>) biz.get("royalty_parameters")).get(0);
        assertEquals("userId", royalty.get("trans_in_type"));
        assertEquals("3.00", royalty.get("amount"));
        assertThrows(ServiceException.class, () -> c.profitShareReturn(MERCHANT, "MP1001", "PS1", 300));
    }

    // ==================== 通知 ====================

    String signedNotify(Map<String, String> p) {
        Map<String, String> all = new LinkedHashMap<>(p);
        all.put("sign_type", "RSA2");
        all.put("sign", AlipaySigner.sign(alipayKeys.getPrivate(), AlipaySigner.signContent(all, Set.of("sign", "sign_type"))));
        StringBuilder sb = new StringBuilder();
        all.forEach((k, v) -> sb.append(sb.isEmpty() ? "" : "&").append(k).append('=').append(URLEncoder.encode(v, StandardCharsets.UTF_8)));
        return sb.toString();
    }

    Map<String, String> notifyParams() {
        Map<String, String> p = new LinkedHashMap<>();
        p.put("notify_time", "2026-12-10 21:00:00");
        p.put("notify_type", "trade_status_sync");
        p.put("notify_id", "ac05099524730693a8b330c5ecf72da9786");
        p.put("charset", "utf-8");
        p.put("version", "1.0");
        p.put("app_id", APP_ID);
        p.put("auth_app_id", "2021000000000777");
        p.put("trade_no", "2026121022001");
        p.put("out_trade_no", "MP1001");
        p.put("seller_id", PID);
        p.put("trade_status", "TRADE_SUCCESS");
        p.put("total_amount", "12.34");
        p.put("subject", "账单 1");
        return p;
    }

    @Test
    void notifyVerifiesRsa2AndOwnership() {
        AlipayChannelClient c = new AlipayChannelClient(props());
        String body = signedNotify(notifyParams());
        assertEquals("MP1001", c.peekOrderNo(body));
        NotifyResult n = c.verifyNotify(MERCHANT, Map.of(), body);
        assertEquals(new NotifyResult("MP1001", "2026121022001", "SUCCESS", 1234), n);
        assertEquals("success", c.notifyAck());

        // 篡改金额
        String tampered = body.replace("total_amount=12.34", "total_amount=0.01");
        assertBadSign(() -> c.verifyNotify(MERCHANT, Map.of(), tampered));
        // 他人应用 / 他人子商户（签名真实）
        Map<String, String> other = notifyParams();
        other.put("app_id", "2021000000009999");
        assertBadSign(() -> c.verifyNotify(MERCHANT, Map.of(), signedNotify(other)));
        Map<String, String> otherSeller = notifyParams();
        otherSeller.put("seller_id", "2088000000009999");
        assertBadSign(() -> c.verifyNotify(MERCHANT, Map.of(), signedNotify(otherSeller)));
        // 本地应用私钥伪造（不是支付宝签的）
        Map<String, String> forged = new LinkedHashMap<>(notifyParams());
        forged.put("sign", AlipaySigner.sign(appKeys.getPrivate(), AlipaySigner.signContent(forged, Set.of())));
        assertBadSign(() -> c.verifyNotify(MERCHANT, Map.of(), signedFormRaw(forged)));

        Map<String, String> closed = notifyParams();
        closed.put("trade_status", "TRADE_CLOSED");
        assertEquals("CLOSED", c.verifyNotify(MERCHANT, Map.of(), signedNotify(closed)).status());
    }

    static String signedFormRaw(Map<String, String> p) {
        StringBuilder sb = new StringBuilder();
        p.forEach((k, v) -> sb.append(sb.isEmpty() ? "" : "&").append(k).append('=').append(URLEncoder.encode(v, StandardCharsets.UTF_8)));
        return sb.toString();
    }

    static void assertBadSign(Executable e) {
        ServiceException ex = assertThrows(ServiceException.class, e::run);
        assertEquals(MoozuPayErrorCodes.PAY_NOTIFY_BAD_SIGN.getCode(), ex.getCode());
    }

    interface Executable {
        void run();
    }

    // ==================== 响应验签 / 错误 / 超时 ====================

    @Test
    void tamperedResponseIsRejected() {
        handlers.put("alipay.trade.query", b -> "{\"code\":\"10000\",\"msg\":\"Success\",\"trade_no\":\"T9\",\"trade_status\":\"TRADE_SUCCESS\",\"total_amount\":\"12.34\"}");
        tamperResponse = true;
        ServiceException e = assertThrows(ServiceException.class, () -> new AlipayChannelClient(props()).query(MERCHANT, "MP1001"));
        assertTrue(e.getMessage().contains("验签失败"), e.getMessage());
    }

    @Test
    void wrongAppKeyIsReportedAsSignatureError() {
        requestVerifyKey = alipayKeys.getPublic(); // 假网关上登记的应用公钥与本地私钥不配对
        handlers.put("alipay.trade.query", b -> "{\"code\":\"10000\"}");
        ServiceException e = assertThrows(ServiceException.class, () -> new AlipayChannelClient(props()).query(MERCHANT, "MP1001"));
        assertTrue(e.getMessage().contains("签名错误"), e.getMessage());
    }

    @Test
    void timeoutBecomesChannelError() {
        delayMillis = 1500;
        handlers.put("alipay.trade.query", b -> "{\"code\":\"10000\",\"msg\":\"Success\",\"trade_status\":\"TRADE_SUCCESS\",\"total_amount\":\"1.00\"}");
        AlipayProperties p = props();
        p.setTimeoutMillis(200);
        ServiceException e = assertThrows(ServiceException.class, () -> new AlipayChannelClient(p).query(MERCHANT, "MP1001"));
        assertEquals(MoozuPayErrorCodes.PAY_CHANNEL_ERROR.getCode(), e.getCode());
        assertTrue(e.getMessage().contains("超时"));
    }

    @Test
    void missingConfigFailsFastWithoutLeakingSecrets() {
        AlipayProperties p = props();
        p.setAppId(null);
        assertTrue(assertThrows(IllegalStateException.class, () -> new AlipayChannelClient(p)).getMessage().contains("app-id"));
        AlipayProperties bad = props();
        bad.setPrivateKey("not-a-key-SECRET");
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> new AlipayChannelClient(bad));
        assertFalse(e.getMessage().contains("SECRET"));
        AlipayProperties noPub = props();
        noPub.setAlipayPublicKey(null);
        assertTrue(assertThrows(IllegalStateException.class, () -> new AlipayChannelClient(noPub)).getMessage().contains("alipay-public-key"));
    }

    @Test
    void amountsAreExact() {
        assertEquals("0.01", AlipayChannelClient.yuan(1));
        assertEquals("1234567.89", AlipayChannelClient.yuan(123456789));
        assertEquals(1230, AlipayChannelClient.fen("12.30"));
        assertEquals(-500, AlipayChannelClient.fen("-5.00"));
    }

    // ==================== 对账单 ====================

    @Test
    void statementDownloadsAndParsesGbkZip() throws Exception {
        Charset gbk = Charset.forName("GBK");
        String detail = "#支付宝业务明细查询\n#账号：[20880000000000010156]\n#起始日期：[2026年12月10日 00:00:00]   终止日期：[2026年12月11日 00:00:00]\n"
                + "#-----------------------------------------业务明细列表----------------------------------------\n"
                + "支付宝交易号,商户订单号,业务类型,商品名称,创建时间,完成时间,门店编号,门店名称,操作员,终端号,对方账户,订单金额（元）,商家实收（元）,支付宝红包（元）,集分宝（元）,支付宝优惠（元）,商家优惠（元）,券核销金额（元）,券名称,商家红包消费金额（元）,卡消费金额（元）,退款批次号/请求号,服务费（元）,分润（元）,备注\n"
                + "2026121022001\t,MP1001\t,交易,账单 1,2026-12-10 20:00:00,2026-12-10 20:00:05,,,,,abc***@x.com,12.34,12.34,0.00,0.00,0.00,0.00,0.00,,0.00,0.00,,-0.07,0.00,\n"
                + "2026121022001\t,MP1001\t,退款,账单 1,2026-12-10 21:00:00,2026-12-10 21:00:01,,,,,abc***@x.com,-5.00,-5.00,0.00,0.00,0.00,0.00,0.00,,0.00,0.00,RF1\t,0.03,0.00,\n"
                + "#-----------------------------------------业务明细列表结束------------------------------------\n#交易合计：1笔，商家实收：12.34元\n";
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        try (ZipOutputStream z = new ZipOutputStream(bos, gbk)) {
            z.putNextEntry(new ZipEntry("20880000000000010156_20261210_业务明细.csv"));
            z.write(detail.getBytes(gbk));
            z.closeEntry();
            z.putNextEntry(new ZipEntry("20880000000000010156_20261210_业务明细(汇总).csv"));
            z.write("#汇总\n门店编号,门店名称,交易订单总笔数\n,,1\n".getBytes(gbk));
            z.closeEntry();
        }
        billZip = bos.toByteArray();
        handlers.put("alipay.data.dataservice.bill.downloadurl.query",
                b -> "{\"code\":\"10000\",\"msg\":\"Success\",\"bill_download_url\":\"" + base + "/bill.zip\"}");
        List<StatementLine> lines = new AlipayChannelClient(props()).statement(MERCHANT, LocalDate.of(2026, 12, 10));
        assertEquals(List.of(new StatementLine("PAY", "MP1001", "2026121022001", 1234),
                new StatementLine("REFUND", "MP1001", "RF1", 500)), lines);
        Map<String, Object> biz = JsonUtils.parseObject(lastRequest("alipay.data.dataservice.bill.downloadurl.query").get("biz_content"), Map.class);
        assertEquals(Map.of("bill_type", "trade", "bill_date", "2026-12-10"), biz);

        handlers.put("alipay.data.dataservice.bill.downloadurl.query",
                b -> "{\"code\":\"40004\",\"msg\":\"Business Failed\",\"sub_code\":\"isp.bill_not_exist\",\"sub_msg\":\"账单不存在\"}");
        assertTrue(new AlipayChannelClient(props()).statement(MERCHANT, LocalDate.of(2026, 12, 10)).isEmpty());
    }

    // ==================== 证书模式 ====================

    record Issued(PrivateKey key, X509Certificate cert) {
    }

    static Issued keytool(Path dir, String alias, String keyalg, String dname) throws Exception {
        Path ks = dir.resolve(alias + ".p12");
        // 支付宝根证书文件里 RSA 根证书是 sha1WithRSA / sha256WithRSA，另有 ECC 根证书（不参与 SN）
        Process p = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "keytool").toString(),
                "-genkeypair", "-alias", alias, "-keyalg", keyalg, "-keysize", "RSA".equals(keyalg) ? "2048" : "256",
                "-sigalg", "RSA".equals(keyalg) ? "SHA256withRSA" : "SHA256withECDSA",
                "-dname", dname, "-validity", "30",
                "-keystore", ks.toString(), "-storetype", "PKCS12", "-storepass", "changeit", "-keypass", "changeit")
                .redirectErrorStream(true).start();
        String out = new String(p.getInputStream().readAllBytes());
        assertEquals(0, p.waitFor(), out);
        KeyStore store = KeyStore.getInstance("PKCS12");
        try (var in = Files.newInputStream(ks)) {
            store.load(in, "changeit".toCharArray());
        }
        return new Issued((PrivateKey) store.getKey(alias, "changeit".toCharArray()), (X509Certificate) store.getCertificate(alias));
    }

    @Test
    void certModeSendsCertSnAndVerifiesWithAlipayCert(@TempDir Path dir) throws Exception {
        Issued app = keytool(dir, "app", "RSA", "CN=moozu-app,O=Moozu,C=CN");
        Issued alipay = keytool(dir, "alipay", "RSA", "CN=Alipay Open Platform,OU=Alipay,O=Ant Financial,C=CN");
        Issued rootRsa = keytool(dir, "rootrsa", "RSA", "CN=Ant Financial Certification Authority R1,O=Ant Financial,C=CN");
        Issued rootEc = keytool(dir, "rootec", "EC", "CN=Ant Financial Certification Authority E1,O=Ant Financial,C=CN");
        Path appCert = dir.resolve("appCertPublicKey.crt");
        Path alipayCert = dir.resolve("alipayCertPublicKey_RSA2.crt");
        Path rootCert = dir.resolve("alipayRootCert.crt");
        Files.writeString(appCert, pem("CERTIFICATE", app.cert().getEncoded()));
        Files.writeString(alipayCert, pem("CERTIFICATE", alipay.cert().getEncoded()));
        Files.writeString(rootCert, pem("CERTIFICATE", rootEc.cert().getEncoded()) + pem("CERTIFICATE", rootRsa.cert().getEncoded()));
        Path keyFile = dir.resolve("app_private_key.pem");
        Files.writeString(keyFile, pem("PRIVATE KEY", app.key().getEncoded()));

        AlipayProperties p = props();
        p.setSignMode(AlipayProperties.SIGN_CERT);
        p.setPrivateKey(null);
        p.setPrivateKeyPath(keyFile.toString());
        p.setAlipayPublicKey(null);
        p.setAppCertPath(appCert.toString());
        p.setAlipayCertPath(alipayCert.toString());
        p.setAlipayRootCertPath(rootCert.toString());
        requestVerifyKey = app.cert().getPublicKey();
        responseKey = alipay.key();
        alipayCertSnInResponse = AlipaySigner.certSn(alipay.cert());
        handlers.put("alipay.trade.query", b -> "{\"code\":\"10000\",\"msg\":\"Success\",\"trade_no\":\"T9\",\"trade_status\":\"TRADE_SUCCESS\",\"total_amount\":\"12.34\"}");

        AlipayChannelClient c = new AlipayChannelClient(p);
        assertEquals("SUCCESS", c.query(MERCHANT, "MP1001").status());
        Map<String, String> req = lastRequest("alipay.trade.query");
        assertEquals(AlipaySigner.certSn(app.cert()), req.get("app_cert_sn"));
        assertEquals(AlipaySigner.certSn(rootRsa.cert()), req.get("alipay_root_cert_sn"), "根证书 SN 只算 RSA 签名的证书");
        assertTrue(req.get("app_cert_sn").matches("[0-9a-f]{32}"));

        // 支付宝换了证书（响应里的 alipay_cert_sn 与本地不符）
        alipayCertSnInResponse = "0".repeat(32);
        ServiceException e = assertThrows(ServiceException.class, () -> c.query(MERCHANT, "MP1001"));
        assertTrue(e.getMessage().contains("证书已更换"));
    }

}
