package cn.iocoder.yudao.module.app.wechat;

import cn.iocoder.yudao.module.app.framework.MiniAppProperties;
import cn.iocoder.yudao.module.marketing.channel.TouchChannel;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** 小程序订阅消息触达通道：事务消息 JSON 原样下发；营销纯文本用配置的营销通知模板；失败返回失败结果不抛异常 */
class WxSubscribeTouchChannelTest {

    record Sent(String openId, String templateId, String page, Map<String, String> data) {
    }

    final List<Sent> sent = new ArrayList<>();
    final MiniAppProperties props = new MiniAppProperties();
    final WxSubscribeTouchChannel channel = new WxSubscribeTouchChannel();

    WxSubscribeTouchChannelTest() {
        WxMiniClient client = new MockWxMiniClient(props) {
            @Override
            public void sendSubscribeMessage(String openId, String templateId, String page, Map<String, String> data) {
                if ("boom".equals(templateId)) {
                    throw new IllegalStateException("43101 user refuse to accept the msg");
                }
                sent.add(new Sent(openId, templateId, page, data));
            }
        };
        ReflectionTestUtils.setField(channel, "miniWxClient", client);
        ReflectionTestUtils.setField(channel, "miniAppProperties", props);
    }

    @Test
    void transactionalJsonIsSentAsIs() {
        String content = WxSubscribeTouchChannel.encode("tpl-bill", "pages/index/index?x=1", Map.of("amount1", "12.00"));
        TouchChannel.Result r = channel.send(TouchChannel.MINI_APP, "openid-1", content);
        assertTrue(r.success());
        assertEquals(List.of(new Sent("openid-1", "tpl-bill", "pages/index/index?x=1", Map.of("amount1", "12.00"))), sent);
        assertEquals(java.util.Set.of(TouchChannel.MINI_APP), channel.channels());
    }

    @Test
    void plainTextUsesMarketingTemplate() {
        TouchChannel.Result r = channel.send(TouchChannel.MINI_APP, "openid-2", "周末K歌满 300 减 50，欢迎光临本店");
        assertTrue(r.success());
        assertEquals(1, sent.size());
        assertEquals(props.getWechat().getTemplates().get(WxSubscribeTouchChannel.MARKETING_TEMPLATE_KEY), sent.get(0).templateId());
        assertTrue(sent.get(0).data().get("thing1").length() <= 20, "thing 类字段微信限 20 字");
    }

    @Test
    void failuresAreResultsNotExceptions() {
        assertFalse(channel.send(TouchChannel.SMS, "openid", "x").success());
        assertFalse(channel.send(TouchChannel.MINI_APP, " ", "x").success());
        TouchChannel.Result r = channel.send(TouchChannel.MINI_APP, "openid", WxSubscribeTouchChannel.encode("boom", "p", Map.of()));
        assertFalse(r.success());
        assertTrue(r.failReason().contains("43101"));
        props.getWechat().getTemplates().remove(WxSubscribeTouchChannel.MARKETING_TEMPLATE_KEY);
        assertFalse(channel.send(TouchChannel.MINI_APP, "openid", "纯文本").success());
        assertTrue(sent.isEmpty());
    }

}
