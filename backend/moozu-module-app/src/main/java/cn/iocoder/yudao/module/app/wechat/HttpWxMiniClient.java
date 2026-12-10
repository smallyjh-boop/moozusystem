package cn.iocoder.yudao.module.app.wechat;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.module.app.framework.MiniAppProperties;
import lombok.extern.slf4j.Slf4j;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.app.enums.MiniAppErrorCodes.*;

/**
 * 微信小程序服务端接口的真实实现（moozu.app.wechat.mode=REAL 时启用），按微信官方文档：
 * <ul>
 *     <li>接口调用凭证：POST /cgi-bin/stable_token（稳定版，多实例不会互相刷掉），进程内缓存，提前 5 分钟刷新</li>
 *     <li>登录：GET /sns/jscode2session</li>
 *     <li>手机号：POST /wxa/business/getuserphonenumber</li>
 *     <li>小程序码：POST /wxa/getwxacodeunlimit（成功返回图片，失败返回 JSON）</li>
 *     <li>订阅消息：POST /cgi-bin/message/subscribe/send</li>
 * </ul>
 * AppSecret 只从配置占位符 ${MOOZU_WX_APP_SECRET} 注入。服务器出口需在小程序后台配置"服务器域名"与 IP 白名单（见 HANDOVER 上线清单）。
 * TODO 多实例部署时凭证放 Redis 共享（stable_token 本身允许多实例各自获取，暂不必须）。
 */
@Slf4j
public class HttpWxMiniClient implements WxMiniClient {

    static final String BASE = "https://api.weixin.qq.com";

    private final MiniAppProperties.Wechat config;
    private final HttpClient http;
    private volatile String accessToken;
    private volatile Instant accessTokenExpiresAt = Instant.EPOCH;

    public HttpWxMiniClient(MiniAppProperties properties) {
        this.config = properties.getWechat();
        if (StrUtil.isBlank(config.getAppId()) || StrUtil.isBlank(config.getAppSecret())) {
            throw new IllegalStateException("moozu.app.wechat.mode=REAL 需要 app-id 与 app-secret（环境变量 MOOZU_WX_APP_SECRET）");
        }
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    }

    @Override
    public String channel() {
        return "WECHAT";
    }

    @Override
    public String appId() {
        return config.getAppId();
    }

    @Override
    public Session code2Session(String code) {
        String url = BASE + "/sns/jscode2session?appid=" + enc(config.getAppId()) + "&secret=" + enc(config.getAppSecret())
                + "&js_code=" + enc(code) + "&grant_type=authorization_code";
        Map<String, Object> r = json(send(HttpRequest.newBuilder(URI.create(url)).GET()));
        if (r.get("openid") == null) {
            throw exception(WX_LOGIN_FAILED, r.get("errcode") + " " + r.get("errmsg"));
        }
        return new Session((String) r.get("openid"), (String) r.get("unionid"));
    }

    @Override
    @SuppressWarnings("unchecked")
    public Phone getPhoneNumber(String code) {
        Map<String, Object> r = json(post("/wxa/business/getuserphonenumber", Map.of("code", code)));
        Map<String, Object> info = (Map<String, Object>) r.get("phone_info");
        if (info == null) {
            throw exception(WX_PHONE_FAILED, r.get("errcode") + " " + r.get("errmsg"));
        }
        return new Phone(String.valueOf(info.get("countryCode")), String.valueOf(info.get("purePhoneNumber")));
    }

    @Override
    public byte[] getUnlimitedQrCode(String scene, String page, int width) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("scene", scene);
        body.put("page", page);
        body.put("check_path", false);
        body.put("env_version", config.getEnvVersion());
        body.put("width", width);
        byte[] bytes = post("/wxa/getwxacodeunlimit", body);
        if (bytes.length > 0 && bytes[0] == '{') {
            Map<String, Object> err = json(bytes);
            throw exception(WX_API_ERROR, err.get("errcode") + " " + err.get("errmsg"));
        }
        return bytes;
    }

    @Override
    public void sendSubscribeMessage(String openId, String templateId, String page, Map<String, String> data) {
        Map<String, Object> values = new LinkedHashMap<>();
        data.forEach((k, v) -> values.put(k, Map.of("value", v)));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("touser", openId);
        body.put("template_id", templateId);
        body.put("page", page);
        body.put("data", values);
        body.put("miniprogram_state", switch (config.getEnvVersion()) {
            case "trial" -> "trial";
            case "develop" -> "developer";
            default -> "formal";
        });
        Map<String, Object> r = json(post("/cgi-bin/message/subscribe/send", body));
        Object errcode = r.get("errcode");
        if (errcode != null && !"0".equals(String.valueOf(errcode))) {
            throw exception(WX_API_ERROR, errcode + " " + r.get("errmsg"));
        }
    }

    // ==================== 内部 ====================

    private byte[] post(String path, Object body) {
        String url = BASE + path + "?access_token=" + enc(accessToken());
        return send(HttpRequest.newBuilder(URI.create(url))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JsonUtils.toJsonString(body))));
    }

    private synchronized String accessToken() {
        if (accessToken != null && Instant.now().isBefore(accessTokenExpiresAt)) {
            return accessToken;
        }
        Map<String, Object> body = Map.of("grant_type", "client_credential", "appid", config.getAppId(),
                "secret", config.getAppSecret(), "force_refresh", false);
        Map<String, Object> r = json(send(HttpRequest.newBuilder(URI.create(BASE + "/cgi-bin/stable_token"))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(JsonUtils.toJsonString(body)))));
        if (r.get("access_token") == null) {
            throw exception(WX_API_ERROR, r.get("errcode") + " " + r.get("errmsg"));
        }
        accessToken = (String) r.get("access_token");
        long expiresIn = ((Number) r.getOrDefault("expires_in", 7200)).longValue();
        accessTokenExpiresAt = Instant.now().plusSeconds(Math.max(60, expiresIn - 300));
        return accessToken;
    }

    private byte[] send(HttpRequest.Builder builder) {
        try {
            HttpResponse<byte[]> resp = http.send(builder.timeout(Duration.ofSeconds(10)).build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            if (resp.statusCode() / 100 != 2) {
                throw exception(WX_API_ERROR, "HTTP " + resp.statusCode());
            }
            return resp.body();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw exception(WX_API_ERROR, "interrupted");
        } catch (java.io.IOException e) {
            throw exception(WX_API_ERROR, e.getMessage());
        }
    }

    private static Map<String, Object> json(byte[] bytes) {
        Map<String, Object> m = JsonUtils.parseMap(new String(bytes, StandardCharsets.UTF_8));
        return m == null ? Map.of() : m;
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }

}
