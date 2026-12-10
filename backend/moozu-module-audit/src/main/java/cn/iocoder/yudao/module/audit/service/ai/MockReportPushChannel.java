package cn.iocoder.yudao.module.audit.service.ai;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedDeque;

/**
 * 模拟触达通道：记录发送内容（内存里保留最近 200 条，并写日志），不对外发送。
 * 推送结果（通道、对象、消息编号、次数）落在 moozu_report_ai_daily 上，端到端用它核对。
 */
@Slf4j
@Component
public class MockReportPushChannel implements ReportPushChannel {

    public static final String CODE = "MOCK";
    private static final int KEEP = 200;

    public record Sent(String messageId, Long tenantId, Long storeId, String target, String title, String content,
                       Instant sentAt) {
    }

    private final Deque<Sent> outbox = new ConcurrentLinkedDeque<>();

    @Override
    public String code() {
        return CODE;
    }

    @Override
    public String push(Long tenantId, Long storeId, String target, String title, String content) {
        String id = "mock-" + UUID.randomUUID();
        outbox.addFirst(new Sent(id, tenantId, storeId, target, title, content, Instant.now()));
        while (outbox.size() > KEEP) {
            outbox.pollLast();
        }
        log.info("[report] 模拟推送日报 {} → 品牌 {} 门店 {} {}：{}", id, tenantId, storeId, target, title);
        return id;
    }

    /** 某门店最近发送的消息（调试用） */
    public List<Sent> recent(Long tenantId, Long storeId) {
        List<Sent> out = new ArrayList<>();
        for (Sent s : outbox) {
            if (s.tenantId().equals(tenantId) && s.storeId().equals(storeId)) {
                out.add(s);
            }
        }
        return out;
    }

}
