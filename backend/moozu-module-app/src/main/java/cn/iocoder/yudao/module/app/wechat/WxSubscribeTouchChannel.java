package cn.iocoder.yudao.module.app.wechat;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.module.app.framework.MiniAppProperties;
import cn.iocoder.yudao.module.marketing.channel.TouchChannel;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 营销触达通道的"小程序订阅消息"真实实现（moozu.app.wechat.mode=REAL 时加载，排在模拟通道之前）。
 * <ul>
 *     <li>事务消息（加钟待确认、账单待付等，由 {@code MiniMessageService} 发）：content 是 JSON
 *     {@code {"templateId","page","data"}}，原样调微信 subscribeMessage.send</li>
 *     <li>营销活动（N 的 MktTouchService 发，content 是纯文本）：用配置的 {@value #MARKETING_TEMPLATE_KEY} 模板，
 *     文本放进 {@code thing1}（模板字段名按小程序后台实际选用的模板调整）</li>
 * </ul>
 * 失败不抛异常，返回失败结果（与触达通道接口约定一致）。模板编号全部来自配置 moozu.app.wechat.templates。
 */
@Slf4j
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
@ConditionalOnProperty(prefix = "moozu.app.wechat", name = "mode", havingValue = "REAL")
public class WxSubscribeTouchChannel implements TouchChannel {

    public static final String MARKETING_TEMPLATE_KEY = "MARKETING_NOTICE";

    @Resource
    private WxMiniClient miniWxClient;
    @Resource
    private MiniAppProperties miniAppProperties;

    /** 事务消息的内容格式 */
    public record SubscribeContent(String templateId, String page, Map<String, String> data) {
    }

    public static String encode(String templateId, String page, Map<String, String> data) {
        return JsonUtils.toJsonString(new SubscribeContent(templateId, page, data));
    }

    @Override
    public java.util.Set<String> channels() {
        return java.util.Set.of(MINI_APP);
    }

    @Override
    public Result send(String channel, String address, String content) {
        if (!MINI_APP.equals(channel) || StrUtil.isBlank(address)) {
            return Result.fail("小程序订阅消息：通道或收件人无效");
        }
        try {
            SubscribeContent c = parse(content);
            if (c == null) {
                return Result.fail("未配置营销通知模板（moozu.app.wechat.templates." + MARKETING_TEMPLATE_KEY + "）");
            }
            miniWxClient.sendSubscribeMessage(address, c.templateId(), c.page(), c.data());
            return Result.ok(null);
        } catch (RuntimeException e) {
            log.warn("[小程序订阅消息] 发送失败 template={}", content == null ? null : StrUtil.subPre(content, 40), e);
            return Result.fail(StrUtil.maxLength(e.getMessage(), 200));
        }
    }

    private SubscribeContent parse(String content) {
        String s = StrUtil.nullToEmpty(content).trim();
        if (s.startsWith("{")) {
            SubscribeContent c = JsonUtils.parseObject(s, SubscribeContent.class);
            if (c != null && StrUtil.isNotBlank(c.templateId())) {
                return c;
            }
        }
        String templateId = miniAppProperties.getWechat().getTemplates().get(MARKETING_TEMPLATE_KEY);
        if (StrUtil.isBlank(templateId)) {
            return null;
        }
        Map<String, String> data = new LinkedHashMap<>();
        data.put("thing1", StrUtil.maxLength(s, 17));
        return new SubscribeContent(templateId, miniAppProperties.getWechat().getEntryPage(), data);
    }

}
