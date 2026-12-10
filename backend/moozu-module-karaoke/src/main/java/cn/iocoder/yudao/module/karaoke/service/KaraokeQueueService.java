package cn.iocoder.yudao.module.karaoke.service;

import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils;
import cn.iocoder.yudao.module.karaoke.dal.dataobject.KaraokeCommandDO;
import cn.iocoder.yudao.module.karaoke.dal.dataobject.KaraokePlayRecordDO;
import cn.iocoder.yudao.module.karaoke.dal.dataobject.KaraokeQueueDO;
import cn.iocoder.yudao.module.karaoke.dal.mysql.KaraokeCommandMapper;
import cn.iocoder.yudao.module.karaoke.dal.mysql.KaraokePlayRecordMapper;
import cn.iocoder.yudao.module.karaoke.dal.mysql.KaraokeQueueMapper;
import cn.iocoder.yudao.module.karaoke.framework.KaraokeProperties;
import cn.iocoder.yudao.module.karaoke.provider.spi.*;
import cn.iocoder.yudao.module.karaoke.queue.QueueCommand;
import cn.iocoder.yudao.module.karaoke.queue.QueueEntry;
import cn.iocoder.yudao.module.karaoke.queue.QueueReducer;
import cn.iocoder.yudao.module.karaoke.queue.QueueState;
import cn.iocoder.yudao.module.store.service.store.BusinessDayUtils;
import cn.iocoder.yudao.module.trade.dal.dataobject.RoomOccupancyDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.RoomSessionDO;
import cn.iocoder.yudao.module.trade.dal.mysql.RoomOccupancyMapper;
import cn.iocoder.yudao.module.trade.service.TradeClock;
import cn.iocoder.yudao.module.trade.service.session.RoomSessionService;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import jakarta.annotation.Resource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Function;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.karaoke.enums.KaraokeErrorCodes.*;

/**
 * 已点队列（门店级，必须在门店上下文中调用）。
 *
 * <p>播放盒本地为准：每次点歌操作生成一条带递增 seq 的指令，云端镜像先按指令"乐观"更新供客户端展示；
 * 播放盒拉取指令执行后回报"队列快照 + 已执行到的 seq"，云端以回报为准重算镜像（快照 + 重放未确认指令）。
 *
 * <p>并发：同一会话的写操作在事务内对队列行 {@code SELECT ... FOR UPDATE} 串行化，seq 在锁内分配，
 * 指令、镜像、点歌记录同一事务写入——多人同时点歌不丢不重、顺序就是 seq 顺序。
 * 没用 Redis 原子操作：seq 与指令 / 点歌记录要同库同事务落盘（Redis 分配 seq 后写库失败会留空洞，还要双写补偿）；
 * 一个包房的并发只有十几个人，行锁足够，不同包房互不影响。
 */
@Service
public class KaraokeQueueService {

    @Resource
    private RoomSessionService sessionService;
    @Resource
    private RoomOccupancyMapper occupancyMapper;
    @Resource
    private KaraokeBindingService bindingService;
    @Resource
    private KaraokeQueueMapper queueMapper;
    @Resource
    private KaraokeCommandMapper commandMapper;
    @Resource
    private KaraokePlayRecordMapper recordMapper;
    @Resource
    private KaraokeMemberResolver memberResolver;
    @Resource
    private KaraokeProperties properties;
    @Resource
    private TransactionTemplate transactionTemplate;
    @Resource
    private TradeClock clock;

    public record OpResult(Long sessionId, String commandId, long seq, String entryId, String delivery) {
    }

    /**
     * 队列视图。
     *
     * @param seq       最新指令序号
     * @param ackedSeq  播放盒已确认的序号（小于 seq 表示还有指令没送达 / 没确认）
     * @param version   镜像版本；客户端带 sinceVersion 轮询，未变化时 unchanged=true 且不返回 state
     * @param changes   sinceSeq 之后的指令（客户端可按 seq 增量应用；播放盒自己引起的变化如唱完切歌没有指令，以 version 为准刷新）
     */
    public record QueueView(Long sessionId, Long roomId, long seq, long ackedSeq, long version, long pendingCount,
                            boolean unchanged, QueueState state, List<QueueCommand> changes) {
    }

    private record Target(RoomSessionDO session, Long roomId, KaraokeBindingService.Bound bound) {
        ProviderContext ctx() {
            return bound.context(session.getId());
        }
    }

    // ========== 搜索 / 详情 / 跳转 ==========

    public SearchPage search(Long sessionId, Long roomId, SearchQuery query) {
        Long room = roomId != null ? roomId : roomOf(sessionId);
        KaraokeBindingService.Bound bound = bindingService.require(room);
        return bound.provider().search(bound.context(sessionId), query);
    }

    public SongInfo songDetail(Long sessionId, Long roomId, String songId) {
        Long room = roomId != null ? roomId : roomOf(sessionId);
        KaraokeBindingService.Bound bound = bindingService.require(room);
        return bound.provider().songDetail(bound.context(sessionId), songId);
    }

    /** C 模式跳转信息（A/B 模式的点歌源不支持，返回明确错误） */
    public RedirectInfo redirect(Long sessionId) {
        Target t = target(sessionId);
        return t.bound().provider().redirect(t.ctx());
    }

    // ========== 点歌操作 ==========

    public OpResult add(Long sessionId, String songId, Long memberId, String idempotencyKey) {
        OpResult replay = replay(idempotencyKey, sessionId, QueueReducer.ADD);
        if (replay != null) {
            return replay;
        }
        Target t = target(sessionId);
        KaraokeProvider provider = t.bound().provider();
        Delivery delivery = provider.queueOperation(t.ctx(), QueueOperation.ADD, songId);
        SongInfo song = provider.songDetail(t.ctx(), songId);
        Long member = memberResolver.resolve(t.session(), memberId);
        Long operator = SecurityFrameworkUtils.getLoginUserId();
        QueueEntry entry = new QueueEntry(String.valueOf(IdWorker.getId()), provider.code(), song.songId(),
                song.title(), song.artist(), operator, member, mediaUrlOf(provider, t.ctx(), song),
                song.durationSec() > 0 ? song.durationSec() : null);
        return submit(t, idempotencyKey, QueueReducer.ADD, delivery, state -> {
            int size = state.getItems().size() + (state.getNowPlaying() == null ? 0 : 1);
            if (size >= properties.getMaxQueueSize()) {
                throw exception(QUEUE_FULL, properties.getMaxQueueSize());
            }
            QueueCommand cmd = new QueueCommand();
            cmd.setEntry(entry);
            return cmd;
        }, (cmd, queue) -> insertPlayRecord(t, entry, song, queue));
    }

    public OpResult top(Long sessionId, String entryId, String idempotencyKey) {
        return entryOp(sessionId, entryId, idempotencyKey, QueueOperation.TOP, QueueReducer.TOP);
    }

    public OpResult remove(Long sessionId, String entryId, String idempotencyKey) {
        return entryOp(sessionId, entryId, idempotencyKey, QueueOperation.REMOVE, QueueReducer.REMOVE);
    }

    /** 播放控制：播放、暂停、切歌、重唱、原唱/伴唱、升降调 */
    public OpResult control(Long sessionId, PlaybackAction action, String idempotencyKey) {
        OpResult replay = replay(idempotencyKey, sessionId, action.name());
        if (replay != null) {
            return replay;
        }
        Target t = target(sessionId);
        Delivery delivery = t.bound().provider().playbackControl(t.ctx(), action);
        return submit(t, idempotencyKey, action.name(), delivery, state -> new QueueCommand(), null);
    }

    private OpResult entryOp(Long sessionId, String entryId, String key, QueueOperation op, String type) {
        OpResult replay = replay(key, sessionId, type);
        if (replay != null) {
            return replay;
        }
        Target t = target(sessionId);
        Delivery delivery = t.bound().provider().queueOperation(t.ctx(), op, null);
        return submit(t, key, type, delivery, state -> {
            if (!state.isQueued(entryId)) {
                throw exception(QUEUE_ENTRY_NOT_FOUND, entryId);
            }
            QueueCommand cmd = new QueueCommand();
            cmd.setEntryId(entryId);
            return cmd;
        }, null);
    }

    /** 在队列行锁内分配 seq、写指令、更新镜像（及点歌记录） */
    private OpResult submit(Target t, String key, String type, Delivery delivery,
                            Function<QueueState, QueueCommand> builder, BiConsumer<QueueCommand, KaraokeQueueDO> after) {
        KaraokeQueueDO existing = ensureQueue(t.session(), t.roomId());
        LocalDateTime now = BusinessDayUtils.utc(clock.now());
        try {
            return transactionTemplate.execute(status -> {
                KaraokeQueueDO queue = queueMapper.selectByIdForUpdate(existing.getId());
                QueueState state = parseState(queue.getStateJson());
                QueueCommand cmd = builder.apply(state);
                cmd.setType(type);
                cmd.setCommandId(UUID.randomUUID().toString());
                cmd.setSeq(queue.getSeq() + 1);
                QueueState next = QueueReducer.apply(state, cmd);

                KaraokeCommandDO c = new KaraokeCommandDO();
                c.setQueueId(queue.getId());
                c.setSessionId(queue.getSessionId());
                c.setSeq(cmd.getSeq());
                c.setCommandId(cmd.getCommandId());
                c.setCommandType(type);
                c.setPayloadJson(JsonUtils.toJsonString(cmd));
                c.setIdempotencyKey(key);
                c.setDelivery(delivery.name());
                // B 模式由适配器同步转给原厂，转发成功即视为确认；A 模式等播放盒回报
                c.setStatus(delivery == Delivery.VENDOR ? KaraokeCommandDO.ACKED : KaraokeCommandDO.PENDING);
                c.setSendCount(0);
                c.setAckedAtUtc(delivery == Delivery.VENDOR ? now : null);
                c.setOperatorUserId(SecurityFrameworkUtils.getLoginUserId());
                commandMapper.insert(c);

                queue.setSeq(cmd.getSeq());
                if (delivery == Delivery.VENDOR) {
                    queue.setAckedSeq(cmd.getSeq());
                }
                queue.setVersion(queue.getVersion() + 1);
                queue.setStateJson(JsonUtils.toJsonString(next));
                queue.setRoomId(t.roomId());
                queueMapper.updateById(queue);
                if (after != null) {
                    after.accept(cmd, queue);
                }
                return new OpResult(queue.getSessionId(), cmd.getCommandId(), cmd.getSeq(), entryIdOf(cmd), delivery.name());
            });
        } catch (DuplicateKeyException e) {
            // 同一幂等键并发重放：输家读赢家的结果
            OpResult replay = replay(key, t.session().getId(), type);
            if (replay != null) {
                return replay;
            }
            throw e;
        }
    }

    /** 适配器的可选媒体地址；适配器出错不影响点歌（播放盒会退回地址模板 / 占位画面） */
    private static String mediaUrlOf(KaraokeProvider provider, ProviderContext ctx, SongInfo song) {
        try {
            String url = provider.mediaUrl(ctx, song);
            if (url == null || url.length() > 1024 || !(url.startsWith("http://") || url.startsWith("https://"))) {
                return null;
            }
            return url;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private void insertPlayRecord(Target t, QueueEntry entry, SongInfo song, KaraokeQueueDO queue) {
        KaraokePlayRecordDO r = new KaraokePlayRecordDO();
        r.setSessionId(t.session().getId());
        r.setRoomId(t.roomId());
        r.setBusinessDate(t.session().getBusinessDate());
        r.setMemberId(entry.getMemberId());
        r.setEntryId(entry.getEntryId());
        r.setMode(t.bound().mode().name());
        r.setProviderCode(entry.getProvider());
        r.setSongId(song.songId());
        r.setSongTitle(song.title());
        r.setArtist(song.artist());
        r.setLanguage(song.language());
        r.setRequestedBy(entry.getRequestedBy());
        r.setRequestedAtUtc(BusinessDayUtils.utc(clock.now()));
        recordMapper.insert(r);
    }

    private OpResult replay(String key, Long sessionId, String type) {
        KaraokeCommandDO c = commandMapper.selectByIdempotencyKey(key);
        if (c == null) {
            return null;
        }
        if (!Objects.equals(c.getSessionId(), sessionId) || !Objects.equals(c.getCommandType(), type)) {
            throw exception(IDEMPOTENCY_CONFLICT);
        }
        QueueCommand cmd = JsonUtils.parseObject(c.getPayloadJson(), QueueCommand.class);
        return new OpResult(c.getSessionId(), c.getCommandId(), c.getSeq(), entryIdOf(cmd), c.getDelivery());
    }

    private static String entryIdOf(QueueCommand cmd) {
        return cmd.getEntry() != null ? cmd.getEntry().getEntryId() : cmd.getEntryId();
    }

    // ========== 查询 ==========

    public QueueView get(Long sessionId, Long sinceVersion, Long sinceSeq) {
        KaraokeQueueDO q = queueMapper.selectBySession(sessionId);
        if (q == null) {
            sessionService.validateOpen(sessionId);
            boolean unchanged = sinceVersion != null && sinceVersion == 0;
            return new QueueView(sessionId, roomOf(sessionId), 0, 0, 0, 0, unchanged,
                    unchanged ? null : new QueueState(), List.of());
        }
        boolean unchanged = sinceVersion != null && sinceVersion.equals(q.getVersion());
        List<QueueCommand> changes = List.of();
        if (sinceSeq != null && sinceSeq < q.getSeq()) {
            changes = commandMapper.selectListAfterSeq(sessionId, sinceSeq).stream()
                    .map(c -> JsonUtils.parseObject(c.getPayloadJson(), QueueCommand.class)).toList();
        }
        return new QueueView(sessionId, q.getRoomId(), q.getSeq(), q.getAckedSeq(), q.getVersion(),
                commandMapper.countPending(sessionId), unchanged, unchanged ? null : parseState(q.getStateJson()), changes);
    }

    // ========== 内部 ==========

    private Target target(Long sessionId) {
        RoomSessionDO session = sessionService.validateOpen(sessionId);
        Long roomId = roomOf(sessionId);
        return new Target(session, roomId, bindingService.require(roomId));
    }

    private Long roomOf(Long sessionId) {
        if (sessionId == null) {
            throw exception(SESSION_NO_ROOM);
        }
        RoomOccupancyDO occ = occupancyMapper.selectActiveBySession(sessionId);
        if (occ == null) {
            throw exception(SESSION_NO_ROOM);
        }
        return occ.getRoomId();
    }

    KaraokeQueueDO ensureQueue(RoomSessionDO session, Long roomId) {
        KaraokeQueueDO q = queueMapper.selectBySession(session.getId());
        if (q != null) {
            return q;
        }
        q = new KaraokeQueueDO();
        q.setSessionId(session.getId());
        q.setRoomId(roomId);
        q.setBusinessDate(session.getBusinessDate());
        q.setSeq(0L);
        q.setAckedSeq(0L);
        q.setVersion(0L);
        q.setStateJson(JsonUtils.toJsonString(new QueueState()));
        q.setReportNo(0L);
        try {
            queueMapper.insert(q);
            return q;
        } catch (DuplicateKeyException e) {
            return queueMapper.selectBySession(session.getId());
        }
    }

    static QueueState parseState(String json) {
        QueueState s = JsonUtils.parseObject(json, QueueState.class);
        if (s.getItems() == null) {
            s.setItems(new ArrayList<>());
        }
        return s;
    }

    /** 镜像 = 回报快照 + 依次重放 seq 大于 appliedSeq 的指令（分页取全） */
    QueueState rebuildMirror(Long sessionId, QueueState reported, long appliedSeq) {
        QueueState state = reported;
        long after = appliedSeq;
        while (true) {
            List<KaraokeCommandDO> page = commandMapper.selectListAfterSeq(sessionId, after);
            for (KaraokeCommandDO c : page) {
                state = QueueReducer.apply(state, JsonUtils.parseObject(c.getPayloadJson(), QueueCommand.class));
                after = c.getSeq();
            }
            if (page.size() < 200) {
                return state;
            }
        }
    }

}
