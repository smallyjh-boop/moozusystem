package cn.iocoder.yudao.module.app.service;

import cn.iocoder.yudao.module.app.service.MiniTokenService.RoomPrincipal;
import cn.iocoder.yudao.module.karaoke.provider.spi.PlaybackAction;
import cn.iocoder.yudao.module.karaoke.provider.spi.SearchPage;
import cn.iocoder.yudao.module.karaoke.provider.spi.SearchQuery;
import cn.iocoder.yudao.module.karaoke.service.KaraokeBindingService;
import cn.iocoder.yudao.module.karaoke.service.KaraokeQueueService;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Service;

/**
 * 顾客点歌：统一点歌层的顾客入口。会话编号、包房编号一律取自会话令牌（请求里不收），顾客只能操作本包房当前会话；
 * 幂等键加上令牌前缀（避免与员工端、别的顾客的键撞上）；点歌记录带扫码顾客的会员编号。
 */
@Service
public class CustomerKaraokeService {

    @Resource
    private KaraokeQueueService karaokeQueueService;
    @Resource
    private KaraokeBindingService karaokeBindingService;

    public KaraokeBindingService.RoomCapabilities capabilities(RoomPrincipal p) {
        return p.inStore(() -> karaokeBindingService.capabilities(p.roomId()));
    }

    public SearchPage search(RoomPrincipal p, String keyword, String language, int pageNo, int pageSize) {
        return p.inStore(() -> karaokeQueueService.search(p.sessionId(), null,
                new SearchQuery(keyword, language, Math.max(1, pageNo), Math.min(Math.max(1, pageSize), SearchQuery.MAX_PAGE_SIZE))));
    }

    public KaraokeQueueService.QueueView queue(RoomPrincipal p, Long sinceVersion, Long sinceSeq) {
        return p.inStore(() -> karaokeQueueService.get(p.sessionId(), sinceVersion, sinceSeq));
    }

    public KaraokeQueueService.OpResult add(RoomPrincipal p, String songId, String idempotencyKey) {
        return p.inStore(() -> karaokeQueueService.add(p.sessionId(), songId, p.memberId(), key(p, idempotencyKey)));
    }

    public KaraokeQueueService.OpResult top(RoomPrincipal p, String entryId, String idempotencyKey) {
        return p.inStore(() -> karaokeQueueService.top(p.sessionId(), entryId, key(p, idempotencyKey)));
    }

    public KaraokeQueueService.OpResult remove(RoomPrincipal p, String entryId, String idempotencyKey) {
        return p.inStore(() -> karaokeQueueService.remove(p.sessionId(), entryId, key(p, idempotencyKey)));
    }

    public KaraokeQueueService.OpResult control(RoomPrincipal p, PlaybackAction action, String idempotencyKey) {
        return p.inStore(() -> karaokeQueueService.control(p.sessionId(), action, key(p, idempotencyKey)));
    }

    /** 幂等键：c<令牌编号>:<客户端键>（≤ 64，与点歌层幂等键列长度一致） */
    static String key(RoomPrincipal p, String clientKey) {
        String k = "c" + p.tokenId() + ":" + clientKey;
        return k.length() <= 64 ? k : k.substring(0, 64);
    }

}
