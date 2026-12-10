package cn.iocoder.yudao.module.marketing.channel.real;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.module.marketing.channel.TouchChannel;
import cn.iocoder.yudao.module.member.service.MobileMasker;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import tools.jackson.databind.JsonNode;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.function.Supplier;

/**
 * 阿里云短信（dysmsapi，SendSms，版本 2017-05-25）：按官方文档"RPC 风格签名 V1"自行实现（不引入阿里云 SDK）。
 * <ul>
 *     <li>公共参数 AccessKeyId / Action / Format / RegionId / SignatureMethod=HMAC-SHA1 / SignatureNonce / SignatureVersion=1.0 /
 *     Timestamp（UTC ISO8601）/ Version + 业务参数 PhoneNumbers / SignName / TemplateCode / TemplateParam</li>
 *     <li>规范串 = 参数按键排序、键值分别 percentEncode（URL 编码后 + → %20、* → %2A、%7E → ~）用 &amp; 连接；
 *     待签串 = GET&amp;%2F&amp;percentEncode(规范串)；Signature = Base64(HMAC-SHA1(AccessKeySecret + "&amp;", 待签串))</li>
 *     <li>号码：中国大陆不带区号（138…），其他地区为 区号+号码（852…）</li>
 * </ul>
 */
@Slf4j
public class AliyunSmsTouchChannel implements TouchChannel, Ordered {

    private static final DateTimeFormatter ISO = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'").withZone(ZoneOffset.UTC);

    private final MktTouchProperties.Aliyun cfg;
    private final int timeoutMillis;
    private final HttpClient http;
    private final Supplier<Instant> clock;

    public AliyunSmsTouchChannel(MktTouchProperties.Sms sms) {
        this(sms, Instant::now);
    }

    AliyunSmsTouchChannel(MktTouchProperties.Sms sms, Supplier<Instant> clock) {
        this.cfg = sms.getAliyun();
        TouchHttp.require(cfg.getAccessKeyId(), "moozu.marketing.touch.sms.aliyun.access-key-id");
        TouchHttp.require(cfg.getAccessKeySecret(), "moozu.marketing.touch.sms.aliyun.access-key-secret");
        TouchHttp.require(cfg.getSignName(), "moozu.marketing.touch.sms.aliyun.sign-name");
        TouchHttp.require(cfg.getTemplateCode(), "moozu.marketing.touch.sms.aliyun.template-code");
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
            return Result.fail("阿里云短信只支持 SMS");
        }
        String[] mobile = TouchHttp.splitMobile(address);
        if (mobile == null) {
            return Result.fail("手机号格式不正确");
        }
        Map<String, String> p = new TreeMap<>();
        p.put("AccessKeyId", cfg.getAccessKeyId());
        p.put("Action", "SendSms");
        p.put("Format", "JSON");
        p.put("RegionId", cfg.getRegionId());
        p.put("SignatureMethod", "HMAC-SHA1");
        p.put("SignatureNonce", UUID.randomUUID().toString());
        p.put("SignatureVersion", "1.0");
        p.put("Timestamp", ISO.format(clock.get()));
        p.put("Version", "2017-05-25");
        p.put("PhoneNumbers", "86".equals(mobile[0]) ? mobile[1] : mobile[0] + mobile[1]);
        p.put("SignName", cfg.getSignName());
        p.put("TemplateCode", cfg.getTemplateCode());
        if (!MktTouchProperties.PARAM_NONE.equals(cfg.getTemplateParamMode())) {
            p.put("TemplateParam", JsonUtils.toJsonString(Map.of(cfg.getTemplateParamName(), StrUtil.nullToEmpty(content))));
        }
        String query = canonicalize(p);
        String signature = sign(cfg.getAccessKeySecret(), "GET", query);
        URI uri = URI.create(StrUtil.removeSuffix(cfg.getEndpoint(), "/") + "/?Signature=" + percentEncode(signature) + "&" + query);
        HttpRequest request = HttpRequest.newBuilder(uri).timeout(Duration.ofMillis(timeoutMillis)).GET().build();
        TouchHttp.Response resp = TouchHttp.send(http, request);
        String masked = MobileMasker.mask(mobile[0] + "-" + mobile[1]);
        if (resp.failed()) {
            log.warn("[aliyun-sms] 发送 {} 失败：{}", masked, resp.error());
            return Result.fail("阿里云短信" + resp.error());
        }
        JsonNode root;
        try {
            root = JsonUtils.parseTree(resp.body());
        } catch (RuntimeException e) {
            return Result.fail("阿里云短信响应格式不正确（HTTP " + resp.status() + "）");
        }
        String code = root.path("Code").asString();
        if ("OK".equals(code)) {
            return Result.ok(root.path("BizId").asString());
        }
        log.warn("[aliyun-sms] 发送 {} 失败 {} {}", masked, code, root.path("Message").asString());
        return Result.fail(describe(code, root.path("Message").asString()));
    }

    static String percentEncode(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8).replace("+", "%20").replace("*", "%2A").replace("%7E", "~");
    }

    static String canonicalize(Map<String, String> params) {
        StringJoiner j = new StringJoiner("&");
        new TreeMap<>(params).forEach((k, v) -> j.add(percentEncode(k) + "=" + percentEncode(v)));
        return j.toString();
    }

    static String sign(String accessKeySecret, String method, String canonicalQuery) {
        String stringToSign = method + "&" + percentEncode("/") + "&" + percentEncode(canonicalQuery);
        return Base64.getEncoder().encodeToString(
                TouchHttp.hmac("HmacSHA1", (accessKeySecret + "&").getBytes(StandardCharsets.UTF_8), stringToSign));
    }

    static String describe(String code, String message) {
        String hint = switch (StrUtil.nullToEmpty(code)) {
            case "SignatureDoesNotMatch", "InvalidAccessKeyId.NotFound", "InvalidAccessKeyId.Inactive" -> "AccessKey 错误";
            case "SignatureNonceUsed", "InvalidTimeStamp.Expired" -> "请求时间或随机数无效（服务器时间不准）";
            case "isv.SMS_SIGNATURE_ILLEGAL", "isv.SIGN_NAME_ILLEGAL" -> "短信签名未审核或不正确";
            case "isv.SMS_TEMPLATE_ILLEGAL", "isv.TEMPLATE_MISSING_PARAMETERS", "isv.TEMPLATE_PARAMS_ILLEGAL" -> "短信模板未审核、不正确或参数不符";
            case "isv.MOBILE_NUMBER_ILLEGAL" -> "手机号格式不正确";
            case "isv.BUSINESS_LIMIT_CONTROL", "isv.DAY_LIMIT_CONTROL" -> "单号码发送频率超限";
            case "isv.AMOUNT_NOT_ENOUGH", "isv.OUT_OF_SERVICE" -> "账户余额不足或已停机";
            case "isv.BLACK_KEY_CONTROL_LIMIT" -> "内容含禁止关键字";
            case "isv.PARAM_LENGTH_LIMIT" -> "模板参数超长";
            case "isv.SMS_SIGN_ILLEGAL" -> "签名不可用";
            default -> null;
        };
        String detail = StrUtil.nullToEmpty(code) + (StrUtil.isBlank(message) ? "" : " " + message);
        return hint == null ? "阿里云短信 " + detail : hint + "（阿里云短信 " + detail + "）";
    }

}
