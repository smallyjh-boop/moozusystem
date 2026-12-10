package cn.iocoder.yudao.module.karaoke.service;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.karaoke.dal.dataobject.KaraokeCommandDO;
import cn.iocoder.yudao.module.karaoke.dal.dataobject.KaraokeDeviceDO;
import cn.iocoder.yudao.module.karaoke.dal.dataobject.KaraokePlayRecordDO;
import cn.iocoder.yudao.module.karaoke.dal.dataobject.KaraokeQueueDO;
import cn.iocoder.yudao.module.karaoke.dal.mysql.KaraokeCommandMapper;
import cn.iocoder.yudao.module.karaoke.dal.mysql.KaraokeDeviceMapper;
import cn.iocoder.yudao.module.karaoke.dal.mysql.KaraokePlayRecordMapper;
import cn.iocoder.yudao.module.karaoke.dal.mysql.KaraokeQueueMapper;
import cn.iocoder.yudao.module.karaoke.framework.DeviceAuthenticator;
import cn.iocoder.yudao.module.karaoke.framework.KaraokeProperties;
import cn.iocoder.yudao.module.karaoke.provider.KaraokeProviderRegistry;
import cn.iocoder.yudao.module.karaoke.provider.spi.ProviderContext;
import cn.iocoder.yudao.module.karaoke.provider.spi.ProviderMode;
import cn.iocoder.yudao.module.karaoke.provider.spi.ScoreReport;
import cn.iocoder.yudao.module.karaoke.queue.QueueCommand;
import cn.iocoder.yudao.module.karaoke.queue.QueueState;
import cn.iocoder.yudao.module.store.dal.dataobject.RoomDO;
import cn.iocoder.yudao.module.store.dal.mysql.RoomMapper;
import cn.iocoder.yudao.module.store.service.store.BusinessDayUtils;
import cn.iocoder.yudao.module.trade.dal.dataobject.RoomOccupancyDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.RoomSessionDO;
import cn.iocoder.yudao.module.trade.dal.mysql.RoomOccupancyMapper;
import cn.iocoder.yudao.module.trade.dal.mysql.RoomSessionMapper;
import cn.iocoder.yudao.module.trade.service.TradeClock;
import jakarta.annotation.Resource;
import lombok.Data;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.*;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.karaoke.enums.KaraokeErrorCodes.*;

/**
 * 播放盒：登记 / 轮换密钥（员工接口），拉指令、回报队列快照、回报打分（设备接口，门店上下文由调用方按设备所属门店设置）。
 *
 * <p>本期用 HTTP 长轮询代替 NATS/MQTT。协议语义按架构方案第 7 节设计，换成 MQTT 时只换传输：
 * 指令 = 事件（QoS 0 + 应用层确认：回报的 appliedSeq 即确认，未确认则带同一指令 ID 重发，播放盒按 ID / seq 幂等）；
 * 回报的队列快照 = 状态（以播放盒为准，云端对账）。
 * TODO 接 NATS：指令发 karaoke/{tenant}/{store}/{device}/cmd（QoS 0），快照走保留消息 karaoke/.../state，
 * 云端订阅后调用 {@link #report}；长轮询保留作降级通道。
 */
@Service
public class KaraokeDeviceService {

    @Resource
    private KaraokeDeviceMapper karaokeDeviceMapper;
    @Resource
    private KaraokeQueueMapper queueMapper;
    @Resource
    private KaraokeCommandMapper commandMapper;
    @Resource
    private KaraokePlayRecordMapper recordMapper;
    @Resource
    private RoomOccupancyMapper occupancyMapper;
    @Resource
    private RoomSessionMapper sessionMapper;
    @Resource
    private RoomMapper roomMapper;
    @Resource
    private KaraokeQueueService queueService;
    @Resource
    private KaraokeProviderRegistry registry;
    @Resource
    private KaraokeProperties properties;
    @Resource
    private TransactionTemplate transactionTemplate;
    @Resource
    private TradeClock clock;

    // ========== 登记（员工） ==========

    /**
     * 登记结果：secret 只在登记 / 轮换时返回一次，写进播放盒。
     * bindUri 是登记二维码内容（moozubox://bind?base=&tenant=&store=&device=&secret=&room=），含密钥，同样只返回这一次；
     * 播放盒外壳扫码一次填好全部设置。
     */
    public record DeviceSecret(String deviceCode, Long roomId, int secretVersion, String secret,
                               Long tenantId, Long storeId, String roomNo, String baseUrl, String bindUri) {
    }

    /** 播放盒列表（不含密钥） */
    public record DeviceView(String deviceCode, Long roomId, String roomNo, int secretVersion, int status,
                             LocalDateTime lastSeenAtUtc) {
    }

    public DeviceSecret register(Long roomId, String deviceCode) {
        return register(roomId, deviceCode, null);
    }

    /** @param requestBaseUrl 本次请求的云端地址（未配置 moozu.karaoke.device-base-url 时写进二维码） */
    public DeviceSecret register(Long roomId, String deviceCode, String requestBaseUrl) {
        if (roomMapper.selectById(roomId) == null) {
            throw exception(ROOM_NOT_EXISTS);
        }
        if (karaokeDeviceMapper.selectByCode(deviceCode) != null) {
            throw exception(DEVICE_EXISTS);
        }
        KaraokeDeviceDO d = new KaraokeDeviceDO();
        d.setRoomId(roomId);
        d.setDeviceCode(deviceCode);
        d.setSecretVersion(1);
        d.setStatus(KaraokeDeviceDO.STATUS_ENABLED);
        try {
            karaokeDeviceMapper.insert(d);
        } catch (DuplicateKeyException e) {
            throw exception(DEVICE_EXISTS);
        }
        return secretOf(d, requestBaseUrl);
    }

    public DeviceSecret rotateKey(String deviceCode) {
        return rotateKey(deviceCode, null);
    }

    /** 轮换密钥（旧密钥立即失效；也用于停用后重新启用） */
    public DeviceSecret rotateKey(String deviceCode, String requestBaseUrl) {
        KaraokeDeviceDO d = karaokeDeviceMapper.selectByCode(deviceCode);
        if (d == null) {
            throw exception(DEVICE_NOT_EXISTS);
        }
        karaokeDeviceMapper.rotateKey(d.getId());
        return secretOf(karaokeDeviceMapper.selectById(d.getId()), requestBaseUrl);
    }

    public void disable(String deviceCode) {
        KaraokeDeviceDO d = karaokeDeviceMapper.selectByCode(deviceCode);
        if (d == null) {
            throw exception(DEVICE_NOT_EXISTS);
        }
        d.setStatus(KaraokeDeviceDO.STATUS_DISABLED);
        karaokeDeviceMapper.updateById(d);
    }

    /** 本店播放盒（按设备编号排序） */
    public List<DeviceView> list() {
        List<KaraokeDeviceDO> devices = karaokeDeviceMapper.selectList();
        Map<Long, String> roomNos = new HashMap<>();
        if (!devices.isEmpty()) {
            roomMapper.selectByIds(devices.stream().map(KaraokeDeviceDO::getRoomId).distinct().toList())
                    .forEach(r -> roomNos.put(r.getId(), r.getRoomNo()));
        }
        return devices.stream()
                .sorted(Comparator.comparing(KaraokeDeviceDO::getDeviceCode))
                .map(d -> new DeviceView(d.getDeviceCode(), d.getRoomId(), roomNos.get(d.getRoomId()),
                        d.getSecretVersion(), d.getStatus(), d.getLastSeenAtUtc()))
                .toList();
    }

    private DeviceSecret secretOf(KaraokeDeviceDO d, String requestBaseUrl) {
        if (StrUtil.isBlank(properties.getDeviceMasterKey())) {
            throw exception(DEVICE_AUTH_FAILED, "云端未配置播放盒主密钥");
        }
        Long tenantId = TenantContextHolder.getRequiredTenantId();
        Long storeId = StoreContextHolder.getRequiredStoreId();
        String secret = DeviceAuthenticator.deriveSecret(properties.getDeviceMasterKey(), tenantId, storeId,
                d.getDeviceCode(), d.getSecretVersion());
        RoomDO room = roomMapper.selectById(d.getRoomId());
        String roomNo = room == null ? null : room.getRoomNo();
        String baseUrl = StrUtil.blankToDefault(properties.getDeviceBaseUrl(), requestBaseUrl);
        baseUrl = baseUrl == null ? null : StrUtil.removeSuffix(baseUrl.trim(), "/");
        return new DeviceSecret(d.getDeviceCode(), d.getRoomId(), d.getSecretVersion(), secret, tenantId, storeId,
                roomNo, baseUrl, bindUri(baseUrl, tenantId, storeId, d.getDeviceCode(), secret, roomNo));
    }

    /** 登记二维码内容（与 playerbox-shell 的 BoxConfig.parseBindCode 对应；空值的参数省略） */
    public static String bindUri(String baseUrl, Long tenantId, Long storeId, String deviceCode, String secret,
                                 String roomNo) {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("base", baseUrl);
        params.put("tenant", String.valueOf(tenantId));
        params.put("store", String.valueOf(storeId));
        params.put("device", deviceCode);
        params.put("secret", secret);
        params.put("room", roomNo);
        StringBuilder sb = new StringBuilder("moozubox://bind?");
        params.forEach((k, v) -> {
            if (StrUtil.isBlank(v)) {
                return;
            }
            if (sb.charAt(sb.length() - 1) != '?') {
                sb.append('&');
            }
            sb.append(k).append('=').append(URLEncoder.encode(v, StandardCharsets.UTF_8).replace("+", "%20"));
        });
        return sb.toString();
    }

    // ========== 设备接口 ==========

    @Data
    public static class PullReq {
        /** 播放盒当前持有的会话（没有为空）；与包房当前会话不同则云端返回完整快照让播放盒重建 */
        private Long sessionId;
        /** 播放盒已执行到的 seq */
        private long appliedSeq;
        /** 长轮询等待毫秒（0 = 立即返回） */
        private long waitMs;
    }

    /**
     * @param resync   true：播放盒应丢弃本地队列，用 state 作为基线、appliedSeq 置为 seq（换会话、转房、换机）
     * @param commands seq 大于 appliedSeq 的指令（含此前已下发但未确认的，指令 ID 不变）
     */
    public record PullResp(Long sessionId, Long roomId, long seq, boolean resync, QueueState state,
                           List<QueueCommand> commands) {
    }

    @Data
    public static class ReportReq {
        private Long sessionId;
        /** 已执行到的 seq（即确认） */
        private long appliedSeq;
        /** 回报序号（播放盒单调递增，重启后从云端时间毫秒继续），旧回报丢弃 */
        private long reportNo;
        private QueueState state;
    }

    public record ReportResp(boolean accepted, long ackedSeq, long seq, long version) {
    }

    @Data
    public static class ScoreReq {
        private Long sessionId;
        private String entryId;
        private double score;
    }

    public record ScoreResp(String entryId, int score, boolean recorded) {
    }

    public PullResp pull(KaraokeDeviceDO device, PullReq req) {
        long wait = Math.max(0, Math.min(req.getWaitMs(), properties.getLongPollMaxMs()));
        long deadline = System.currentTimeMillis() + wait;
        while (true) {
            PullResp resp = pullOnce(device, req);
            if (resp.resync() || !resp.commands().isEmpty() || System.currentTimeMillis() >= deadline) {
                return resp;
            }
            try {
                Thread.sleep(properties.getLongPollIntervalMs());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return resp;
            }
        }
    }

    private PullResp pullOnce(KaraokeDeviceDO device, PullReq req) {
        RoomOccupancyDO occ = occupancyMapper.selectOne(RoomOccupancyDO::getActiveRoomId, device.getRoomId());
        if (occ == null) {
            // 包房空闲：播放盒清空本地队列
            return new PullResp(null, device.getRoomId(), 0, req.getSessionId() != null, new QueueState(), List.of());
        }
        Long sessionId = occ.getSessionId();
        KaraokeQueueDO q = queueMapper.selectBySession(sessionId);
        long seq = q == null ? 0 : q.getSeq();
        if (!Objects.equals(sessionId, req.getSessionId())) {
            QueueState baseline = q == null ? new QueueState() : KaraokeQueueService.parseState(q.getStateJson());
            return new PullResp(sessionId, device.getRoomId(), seq, true, baseline, List.of());
        }
        if (q == null || seq <= req.getAppliedSeq()) {
            return new PullResp(sessionId, device.getRoomId(), seq, false, null, List.of());
        }
        List<KaraokeCommandDO> list = commandMapper.selectListAfterSeq(sessionId, req.getAppliedSeq());
        if (!list.isEmpty()) {
            commandMapper.markSent(sessionId, req.getAppliedSeq(), list.getLast().getSeq(),
                    BusinessDayUtils.utc(clock.now()));
        }
        List<QueueCommand> commands = list.stream()
                .map(c -> JsonUtils.parseObject(c.getPayloadJson(), QueueCommand.class)).toList();
        return new PullResp(sessionId, device.getRoomId(), seq, false, null, commands);
    }

    /** 播放盒回报队列快照 + 已执行 seq：确认指令，镜像以回报为准（快照 + 重放未确认指令） */
    public ReportResp report(KaraokeDeviceDO device, ReportReq req) {
        if (req.getSessionId() == null || req.getState() == null) {
            throw exception(DEVICE_REPORT_INVALID, "缺少会话或快照");
        }
        KaraokeQueueDO found = queueMapper.selectBySession(req.getSessionId());
        if (found == null) {
            // 还没人点过歌：播放盒的首次回报建立队列行
            RoomSessionDO session = sessionMapper.selectById(req.getSessionId());
            if (session == null) {
                throw exception(DEVICE_REPORT_INVALID, "会话不存在");
            }
            found = queueService.ensureQueue(session, device.getRoomId());
        }
        KaraokeQueueDO existing = found;
        QueueState reported = req.getState();
        if (reported.getItems() == null) {
            reported.setItems(new ArrayList<>());
        }
        LocalDateTime now = BusinessDayUtils.utc(clock.now());
        return transactionTemplate.execute(status -> {
            KaraokeQueueDO q = queueMapper.selectByIdForUpdate(existing.getId());
            if (req.getReportNo() <= q.getReportNo()) {
                // 乱序 / 重复的旧回报：丢弃
                return new ReportResp(false, q.getAckedSeq(), q.getSeq(), q.getVersion());
            }
            if (req.getAppliedSeq() < 0 || req.getAppliedSeq() > q.getSeq()) {
                throw exception(DEVICE_REPORT_INVALID, "appliedSeq 超出范围");
            }
            // 播放盒为准：即使 appliedSeq 比已确认的小（播放盒重启丢了状态），也按回报重算，之后的指令会再次下发
            QueueState mirror = queueService.rebuildMirror(q.getSessionId(), reported, req.getAppliedSeq());
            String mirrorJson = JsonUtils.toJsonString(mirror);
            if (!mirrorJson.equals(q.getStateJson())) {
                q.setVersion(q.getVersion() + 1);
            }
            q.setStateJson(mirrorJson);
            q.setReportedStateJson(JsonUtils.toJsonString(reported));
            q.setAckedSeq(req.getAppliedSeq());
            q.setReportNo(req.getReportNo());
            q.setReportedAtUtc(now);
            q.setReportedDeviceCode(device.getDeviceCode());
            queueMapper.updateById(q);
            commandMapper.ackUpTo(q.getSessionId(), req.getAppliedSeq(), now);
            return new ReportResp(true, q.getAckedSeq(), q.getSeq(), q.getVersion());
        });
    }

    /** 打分回传：按点歌源口径换算成 0–100，写进点歌记录（同一条只记第一次） */
    public ScoreResp score(KaraokeDeviceDO device, ScoreReq req) {
        KaraokePlayRecordDO record = req.getEntryId() == null ? null : recordMapper.selectByEntryId(req.getEntryId());
        if (record == null || !Objects.equals(record.getSessionId(), req.getSessionId())) {
            throw exception(DEVICE_REPORT_INVALID, "点唱条目不存在");
        }
        ProviderContext ctx = new ProviderContext(StoreContextHolder.getRequiredStoreId(), device.getRoomId(),
                record.getSessionId(), ProviderMode.valueOf(record.getMode()), Map.of());
        int score = registry.get(record.getProviderCode())
                .reportScore(ctx, new ScoreReport(record.getEntryId(), record.getSongId(), req.getScore()));
        boolean recorded = recordMapper.updateScoreIfAbsent(record.getEntryId(), score,
                BusinessDayUtils.utc(clock.now())) == 1;
        return new ScoreResp(record.getEntryId(), recorded ? score : recordMapper.selectByEntryId(record.getEntryId()).getScore(),
                recorded);
    }

}
