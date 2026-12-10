package cn.iocoder.yudao.module.marketing.channel;

import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.member.service.MobileMasker;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedDeque;

/**
 * 模拟触达通道：不真正发送，只记录发送内容（内存，最近 2000 条，按品牌查看；收件地址只记脱敏值）。
 * 默认开启（moozu.marketing.mock-channel.enabled，生产接入真实通道后关闭）。
 * 内容含 {@value #FAIL_MARK} 时返回失败，便于演练通道失败。
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "moozu.marketing.mock-channel.enabled", havingValue = "true", matchIfMissing = true)
public class MockTouchChannel implements TouchChannel {

    private static final int CAPACITY = 2000;
    public static final String FAIL_MARK = "#mock-fail#";

    public record Sent(Long tenantId, String channel, String recipientMasked, String content, String msgId, Instant at) {
    }

    private final Deque<Sent> outbox = new ConcurrentLinkedDeque<>();

    @Override
    public Set<String> channels() {
        return Set.of(SMS, WECOM, MINI_APP);
    }

    @Override
    public Result send(String channel, String address, String content) {
        if (address == null || (content != null && content.contains(FAIL_MARK))) {
            return Result.fail("模拟通道：地址不可达");
        }
        String msgId = "mock-" + UUID.randomUUID();
        String masked = SMS.equals(channel) ? MobileMasker.mask(address)
                : address.substring(0, Math.min(4, address.length())) + "***";
        outbox.addFirst(new Sent(TenantContextHolder.getTenantId(), channel, masked, content, msgId, Instant.now()));
        while (outbox.size() > CAPACITY) {
            outbox.pollLast();
        }
        log.info("[send][模拟通道 {} → {}：{}]", channel, masked, content);
        return Result.ok(msgId);
    }

    /** 当前品牌最近发送的模拟消息 */
    public List<Sent> recent(Long tenantId, int limit) {
        List<Sent> out = new ArrayList<>();
        for (Sent s : outbox) {
            if (s.tenantId() != null && s.tenantId().equals(tenantId)) {
                out.add(s);
                if (out.size() >= limit) {
                    break;
                }
            }
        }
        return out;
    }

}
