package cn.iocoder.yudao.module.marketing.channel.real;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.module.marketing.channel.TouchChannel;
import cn.iocoder.yudao.module.member.service.MobileMasker;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import tools.jackson.databind.JsonNode;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * 腾讯云短信（API 3.0，SendSms，版本 2021-01-11）：按官方文档自行实现 TC3-HMAC-SHA256 签名（不引入 tencentcloud-sdk-java，
 * 它带 okhttp / gson 等一串依赖，这里只需一个 POST）。
 * <ul>
 *     <li>规范请求串 = POST\n/\n\ncontent-type:application/json; charset=utf-8\nhost:{host}\n\ncontent-type;host\n{SHA256(报文)}</li>
 *     <li>待签字符串 = TC3-HMAC-SHA256\n{时间戳}\n{UTC 日期}/sms/tc3_request\n{SHA256(规范请求串)}</li>
 *     <li>签名密钥 = HMAC(HMAC(HMAC("TC3"+SecretKey, 日期), "sms"), "tc3_request")；Authorization 头带 Credential / SignedHeaders / Signature</li>
 * </ul>
 * 模板 + 参数：营销内容作为模板唯一变量（templateParamMode=CONTENT），或固定文案模板不传参（NONE）。
 * 失败（含超时）返回失败结果不抛异常；频控 / 退订由 MktTouchService 处理，与本类无关。
 */
@Slf4j
public class TencentSmsTouchChannel implements TouchChannel, Ordered {

    static final String SERVICE = "sms";
    static final String ACTION = "SendSms";
    static final String VERSION = "2021-01-11";
    static final String CONTENT_TYPE = "application/json; charset=utf-8";

    private final MktTouchProperties.Tencent cfg;
    private final int timeoutMillis;
    private final HttpClient http;
    private final Supplier<Instant> clock;

    public TencentSmsTouchChannel(MktTouchProperties.Sms sms) {
        this(sms, Instant::now);
    }

    TencentSmsTouchChannel(MktTouchProperties.Sms sms, Supplier<Instant> clock) {
        this.cfg = sms.getTencent();
        TouchHttp.require(cfg.getSecretId(), "moozu.marketing.touch.sms.tencent.secret-id");
        TouchHttp.require(cfg.getSecretKey(), "moozu.marketing.touch.sms.tencent.secret-key");
        TouchHttp.require(cfg.getSdkAppId(), "moozu.marketing.touch.sms.tencent.sdk-app-id");
        TouchHttp.require(cfg.getSignName(), "moozu.marketing.touch.sms.tencent.sign-name");
        TouchHttp.require(cfg.getTemplateId(), "moozu.marketing.touch.sms.tencent.template-id");
        this.timeoutMillis = sms.getTimeoutMillis();
        this.http = TouchHttp.client(timeoutMillis);
        this.clock = clock;
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 10;
    }

    @Override
    public Set<String> channels() {
        return Set.of(SMS);
    }

    @Override
    public Result send(String channel, String address, String content) {
        if (!SMS.equals(channel)) {
            return Result.fail("腾讯云短信只支持 SMS");
        }
        String[] mobile = TouchHttp.splitMobile(address);
        if (mobile == null) {
            return Result.fail("手机号格式不正确");
        }
        Map<String, Object> req = new LinkedHashMap<>();
        req.put("PhoneNumberSet", List.of("+" + mobile[0] + mobile[1]));
        req.put("SmsSdkAppId", cfg.getSdkAppId());
        req.put("SignName", cfg.getSignName());
        req.put("TemplateId", cfg.getTemplateId());
        if (!MktTouchProperties.PARAM_NONE.equals(cfg.getTemplateParamMode())) {
            req.put("TemplateParamSet", List.of(StrUtil.nullToEmpty(content)));
        }
        String payload = JsonUtils.toJsonString(req);
        URI uri = URI.create(cfg.getEndpoint());
        String host = uri.getPort() > 0 ? uri.getHost() + ":" + uri.getPort() : uri.getHost();
        long ts = clock.get().getEpochSecond();
        HttpRequest request = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofMillis(timeoutMillis))
                .header("Content-Type", CONTENT_TYPE)
                .header("Authorization", authorization(cfg.getSecretId(), cfg.getSecretKey(), host, ts, payload))
                .header("X-TC-Action", ACTION)
                .header("X-TC-Version", VERSION)
                .header("X-TC-Timestamp", String.valueOf(ts))
                .header("X-TC-Region", cfg.getRegion())
                .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
                .build();
        TouchHttp.Response resp = TouchHttp.send(http, request);
        String masked = MobileMasker.mask(mobile[0] + "-" + mobile[1]);
        if (resp.failed()) {
            log.warn("[tencent-sms] 发送 {} 失败：{}", masked, resp.error());
            return Result.fail("腾讯云短信" + resp.error());
        }
        JsonNode root;
        try {
            root = JsonUtils.parseTree(resp.body()).get("Response");
        } catch (RuntimeException e) {
            root = null;
        }
        if (root == null) {
            return Result.fail("腾讯云短信响应格式不正确（HTTP " + resp.status() + "）");
        }
        JsonNode error = root.get("Error");
        if (error != null) {
            String code = error.path("Code").asString();
            log.warn("[tencent-sms] 发送 {} 失败 {} {}", masked, code, error.path("Message").asString());
            return Result.fail(describe(code, error.path("Message").asString()));
        }
        JsonNode status = root.path("SendStatusSet").path(0);
        String code = status.path("Code").asString();
        if ("Ok".equalsIgnoreCase(code)) {
            return Result.ok(status.path("SerialNo").asString());
        }
        log.warn("[tencent-sms] 发送 {} 失败 {} {}", masked, code, status.path("Message").asString());
        return Result.fail(describe(code, status.path("Message").asString()));
    }

    /** TC3-HMAC-SHA256 的 Authorization 头 */
    static String authorization(String secretId, String secretKey, String host, long timestamp, String payload) {
        String date = DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneOffset.UTC).format(Instant.ofEpochSecond(timestamp));
        String signedHeaders = "content-type;host";
        String canonicalRequest = "POST\n/\n\ncontent-type:" + CONTENT_TYPE + "\nhost:" + host + "\n\n" + signedHeaders + "\n"
                + TouchHttp.sha256Hex(payload);
        String scope = date + "/" + SERVICE + "/tc3_request";
        String stringToSign = "TC3-HMAC-SHA256\n" + timestamp + "\n" + scope + "\n" + TouchHttp.sha256Hex(canonicalRequest);
        byte[] kDate = TouchHttp.hmac("HmacSHA256", ("TC3" + secretKey).getBytes(StandardCharsets.UTF_8), date);
        byte[] kService = TouchHttp.hmac("HmacSHA256", kDate, SERVICE);
        byte[] kSigning = TouchHttp.hmac("HmacSHA256", kService, "tc3_request");
        String signature = HexFormat.of().formatHex(TouchHttp.hmac("HmacSHA256", kSigning, stringToSign));
        return "TC3-HMAC-SHA256 Credential=" + secretId + "/" + scope + ", SignedHeaders=" + signedHeaders + ", Signature=" + signature;
    }

    /** 常见错误码中文说明 */
    static String describe(String code, String message) {
        String hint = switch (StrUtil.nullToEmpty(code)) {
            case "AuthFailure.SignatureFailure", "AuthFailure.SecretIdNotFound", "AuthFailure.InvalidSecretId" -> "密钥错误（SecretId / SecretKey）";
            case "AuthFailure.SignatureExpire" -> "签名过期（服务器时间不准）";
            case "FailedOperation.SignatureIncorrectOrUnapproved" -> "短信签名未审核或不正确";
            case "FailedOperation.TemplateIncorrectOrUnapproved" -> "短信模板未审核或不正确";
            case "FailedOperation.InsufficientBalanceInSmsPackage" -> "短信套餐包余量不足";
            case "FailedOperation.PhoneNumberInBlacklist" -> "号码在黑名单（用户已退订）";
            case "LimitExceeded.PhoneNumberDailyLimit", "LimitExceeded.PhoneNumberOneHourLimit",
                 "LimitExceeded.PhoneNumberThirtySecondLimit", "LimitExceeded.PhoneNumberSameContentDailyLimit" -> "单号码发送频率超限";
            case "InvalidParameterValue.IncorrectPhoneNumber" -> "手机号格式不正确";
            case "InvalidParameterValue.TemplateParameterFormatError", "InvalidParameterValue.TemplateParameterLengthLimit" -> "模板参数格式或长度不符合要求";
            case "UnauthorizedOperation.SmsSdkAppIdVerifyFail" -> "SdkAppId 不正确或无权限";
            default -> null;
        };
        String detail = StrUtil.nullToEmpty(code) + (StrUtil.isBlank(message) ? "" : " " + message);
        return hint == null ? "腾讯云短信 " + detail : hint + "（腾讯云短信 " + detail + "）";
    }

}
