package cn.iocoder.yudao.module.marketing.channel.real;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.module.marketing.channel.TouchChannel;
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
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * 企业微信触达（WECOM），两种方式：
 * <ul>
 *     <li>应用消息（发给企业成员 / 员工）：GET /cgi-bin/gettoken?corpid&amp;corpsecret 取 access_token（缓存到过期前 5 分钟，
 *     遇 40014 / 42001 / 40001 失效即刷新重试一次），POST /cgi-bin/message/send {touser, msgtype=text, agentid, text.content}；
 *     收件地址 = 成员 UserID（多个用 | 分隔）</li>
 *     <li>群机器人：POST /cgi-bin/webhook/send?key=… {msgtype=text, text.content}；收件地址写 {@value #ROBOT_ADDRESS}</li>
 * </ul>
 * 注意：会员营销活动解析出的 WECOM 地址是微信 openid，不是企业成员 UserID——企业微信"应用消息"只能发给本企业成员，
 * 对外客户需走"客户联系"接口（本期不做）。本通道主要用于员工 / 店长通知（如日报、异常提醒）。
 */
@Slf4j
public class WecomTouchChannel implements TouchChannel, Ordered {

    public static final String ROBOT_ADDRESS = "@robot";

    private final MktTouchProperties.Wecom cfg;
    private final HttpClient http;
    private final Supplier<Instant> clock;
    private final boolean appEnabled;
    private final boolean robotEnabled;

    private String accessToken;
    private Instant tokenExpireAt = Instant.EPOCH;

    public WecomTouchChannel(MktTouchProperties.Wecom cfg) {
        this(cfg, Instant::now);
    }

    WecomTouchChannel(MktTouchProperties.Wecom cfg, Supplier<Instant> clock) {
        this.cfg = cfg;
        this.appEnabled = StrUtil.isNotBlank(cfg.getCorpId()) && StrUtil.isNotBlank(cfg.getSecret()) && cfg.getAgentId() != null;
        this.robotEnabled = StrUtil.isNotBlank(cfg.getRobotWebhookKey());
        if (!appEnabled && !robotEnabled) {
            throw new IllegalStateException("moozu.marketing.touch.wecom.mode=REAL 但应用消息（corp-id / agent-id / secret）"
                    + "和群机器人（robot-webhook-key）都未配置");
        }
        this.http = TouchHttp.client(cfg.getTimeoutMillis());
        this.clock = clock;
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 10;
    }

    @Override
    public Set<String> channels() {
        return Set.of(WECOM);
    }

    @Override
    public Result send(String channel, String address, String content) {
        if (!WECOM.equals(channel)) {
            return Result.fail("企业微信通道只支持 WECOM");
        }
        if (StrUtil.isBlank(address)) {
            return Result.fail("收件人为空");
        }
        if (ROBOT_ADDRESS.equals(address)) {
            return robotEnabled ? sendRobot(content) : Result.fail("企业微信群机器人未配置");
        }
        return appEnabled ? sendApp(address, content) : Result.fail("企业微信应用消息未配置");
    }

    // ==================== 群机器人 ====================

    private Result sendRobot(String content) {
        String url = StrUtil.removeSuffix(cfg.getApiBase(), "/") + "/cgi-bin/webhook/send?key="
                + URLEncoder.encode(cfg.getRobotWebhookKey(), StandardCharsets.UTF_8);
        Parsed parsed = postJson(url, Map.of("msgtype", "text", "text", Map.of("content", StrUtil.nullToEmpty(content))));
        if (parsed.error() != null) {
            return Result.fail(parsed.error());
        }
        JsonNode r = parsed.node();
        int code = r.path("errcode").asInt(-1);
        if (code == 0) {
            return Result.ok("robot-" + Instant.now().toEpochMilli());
        }
        log.warn("[wecom] 群机器人发送失败 errcode={} errmsg={}", code, r.path("errmsg").asString());
        return Result.fail(describe(code, r.path("errmsg").asString()));
    }

    // ==================== 应用消息 ====================

    private Result sendApp(String toUser, String content) {
        for (int attempt = 0; attempt < 2; attempt++) {
            Parsed tokenResult = token(attempt > 0);
            if (tokenResult.error() != null) {
                return Result.fail(tokenResult.error());
            }
            String token = tokenResult.node().asString();
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("touser", toUser);
            body.put("msgtype", "text");
            body.put("agentid", cfg.getAgentId());
            body.put("text", Map.of("content", StrUtil.nullToEmpty(content)));
            body.put("safe", 0);
            Parsed parsed = postJson(StrUtil.removeSuffix(cfg.getApiBase(), "/") + "/cgi-bin/message/send?access_token="
                    + URLEncoder.encode(token, StandardCharsets.UTF_8), body);
            if (parsed.error() != null) {
                return Result.fail(parsed.error());
            }
            JsonNode r = parsed.node();
            int code = r.path("errcode").asInt(-1);
            if (isTokenInvalid(code) && attempt == 0) {
                invalidate(token);
                continue;
            }
            if (code != 0) {
                log.warn("[wecom] 应用消息发送失败 errcode={} errmsg={}", code, r.path("errmsg").asString());
                return Result.fail(describe(code, r.path("errmsg").asString()));
            }
            String invalid = r.path("invaliduser").asString();
            if (StrUtil.isNotBlank(invalid)) {
                return Result.fail("企业微信成员不存在或不在应用可见范围：" + invalid);
            }
            return Result.ok(r.path("msgid").asString());
        }
        return Result.fail("企业微信 access_token 刷新后仍无效");
    }

    static boolean isTokenInvalid(int code) {
        return code == 40014 || code == 42001 || code == 40001;
    }

    private synchronized void invalidate(String token) {
        if (token.equals(accessToken)) {
            accessToken = null;
            tokenExpireAt = Instant.EPOCH;
        }
    }

    /** 取 access_token（缓存，过期前 5 分钟刷新）：成功时 node 为令牌文本节点，失败时 error 为原因 */
    private synchronized Parsed token(boolean forceRefresh) {
        Instant now = clock.get();
        if (!forceRefresh && accessToken != null && now.isBefore(tokenExpireAt)) {
            return new Parsed(tools.jackson.databind.node.StringNode.valueOf(accessToken), null);
        }
        String url = StrUtil.removeSuffix(cfg.getApiBase(), "/") + "/cgi-bin/gettoken?corpid="
                + URLEncoder.encode(cfg.getCorpId(), StandardCharsets.UTF_8) + "&corpsecret="
                + URLEncoder.encode(cfg.getSecret(), StandardCharsets.UTF_8);
        TouchHttp.Response resp = TouchHttp.send(http, HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofMillis(cfg.getTimeoutMillis())).GET().build());
        Parsed parsed = parse(resp);
        if (parsed.error() != null) {
            return parsed;
        }
        JsonNode r = parsed.node();
        int code = r.path("errcode").asInt(-1);
        if (code != 0 || StrUtil.isBlank(r.path("access_token").asString())) {
            log.warn("[wecom] 获取 access_token 失败 errcode={} errmsg={}", code, r.path("errmsg").asString());
            return new Parsed(null, describe(code, r.path("errmsg").asString()));
        }
        accessToken = r.path("access_token").asString();
        tokenExpireAt = now.plusSeconds(Math.max(60, r.path("expires_in").asLong(7200) - 300));
        return new Parsed(r.get("access_token"), null);
    }

    // ==================== HTTP ====================

    /** 解析结果：成功 node 非空；超时 / 网络 / 格式错误 error 为说明 */
    record Parsed(JsonNode node, String error) {
    }

    private Parsed postJson(String url, Object body) {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofMillis(cfg.getTimeoutMillis()))
                .header("Content-Type", "application/json; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(JsonUtils.toJsonString(body), StandardCharsets.UTF_8))
                .build();
        return parse(TouchHttp.send(http, request));
    }

    private static Parsed parse(TouchHttp.Response resp) {
        if (resp.failed()) {
            return new Parsed(null, "企业微信" + resp.error());
        }
        try {
            return new Parsed(JsonUtils.parseTree(resp.body()), null);
        } catch (RuntimeException e) {
            return new Parsed(null, "企业微信响应格式不正确（HTTP " + resp.status() + "）");
        }
    }

    static String describe(int code, String msg) {
        String hint = switch (code) {
            case 40013 -> "企业 ID（corpId）不正确";
            case 40001, 40014, 42001 -> "access_token 无效或过期";
            case 40056 -> "AgentId 不正确";
            case 41001, 40091 -> "应用 Secret 不正确";
            case 60020 -> "服务器 IP 不在企业微信可信 IP 白名单";
            case 81013 -> "收件人都不存在或不在应用可见范围";
            case 45009 -> "调用频率超限";
            case 93000 -> "机器人 webhook key 无效";
            case 93004 -> "机器人已被移出群聊";
            case 45033 -> "接口并发调用超限";
            default -> null;
        };
        String detail = code + (StrUtil.isBlank(msg) ? "" : " " + msg);
        return hint == null ? "企业微信 " + detail : hint + "（企业微信 " + detail + "）";
    }

}
