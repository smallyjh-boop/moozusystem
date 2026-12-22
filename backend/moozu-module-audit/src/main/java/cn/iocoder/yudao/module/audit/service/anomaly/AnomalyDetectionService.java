package cn.iocoder.yudao.module.audit.service.anomaly;

import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX;
import cn.iocoder.yudao.module.audit.dal.dataobject.AnomalyEventDO;
import cn.iocoder.yudao.module.audit.dal.mysql.AnomalyEventMapper;
import cn.iocoder.yudao.module.audit.framework.AuditConfigKeys;
import cn.iocoder.yudao.module.audit.service.AuditClock;
import cn.iocoder.yudao.module.audit.service.anomaly.AnomalyRules.Span;
import cn.iocoder.yudao.module.clock.dal.dataobject.ClockOrderDO;
import cn.iocoder.yudao.module.clock.dal.mysql.ClockOrderMapper;
import cn.iocoder.yudao.module.device.dal.dataobject.DeviceDO;
import cn.iocoder.yudao.module.device.dal.dataobject.DevicePowerIntervalDO;
import cn.iocoder.yudao.module.device.dal.mysql.DeviceMapper;
import cn.iocoder.yudao.module.device.enums.DeviceType;
import cn.iocoder.yudao.module.device.service.DevicePowerService;
import cn.iocoder.yudao.module.edge.service.EdgeSyncService;
import cn.iocoder.yudao.module.karaoke.dal.dataobject.KaraokePlayRecordDO;
import cn.iocoder.yudao.module.karaoke.dal.mysql.KaraokePlayRecordMapper;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import cn.iocoder.yudao.module.store.service.config.MoozuConfigService;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillItemDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.RoomOccupancyDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.RoomSessionDO;
import cn.iocoder.yudao.module.trade.dal.mysql.BillItemMapper;
import cn.iocoder.yudao.module.trade.dal.mysql.RoomOccupancyMapper;
import cn.iocoder.yudao.module.trade.dal.mysql.RoomSessionMapper;
import cn.iocoder.yudao.module.trade.service.session.RoomSessionService;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.audit.enums.AuditErrorCodes.ANOMALY_NOT_EXISTS;
import static cn.iocoder.yudao.module.audit.enums.AuditErrorCodes.ANOMALY_STATUS_INVALID;

/**
 * 账实核对（门店级，按营业日，幂等可重跑）：
 * <ol>
 *     <li>开台时长 vs 通电时长（只核对装了继电器的包房；已关台 / 已取消的会话）：会话内未通电、会话前后仍通电</li>
 *     <li>包房有通电无会话：通电区间中不被任何占用段覆盖的时长超过阈值</li>
 *     <li>钟单 vs 账单服务明细：已下钟的钟单没有账单明细，或明细已被冲销</li>
 *     <li>点歌记录有歌但无有效开台：会话不存在 / 已误开台取消，或点歌时间在开台前 / 关台后</li>
 *     <li>断网收银重放：店内金额与云端不一致、离线命令被拒绝（重放后立即登记，见 {@link EdgeReplayIssueListener}）</li>
 * </ol>
 * 结果写异常事件（等级、证据、处理状态），去重键 = 类型 + 对象；重跑只更新证据，不改处理状态。
 */
@Slf4j
@Service
public class AnomalyDetectionService {

    @Resource
    private AnomalyEventMapper anomalyEventMapper;
    @Resource
    private AuditClock auditClock;
    @Resource
    private MoozuConfigService moozuConfigService;
    @Resource
    private DeviceMapper auditDeviceMapper;
    @Resource
    private DevicePowerService auditDevicePowerService;
    @Resource
    private RoomSessionMapper auditSessionMapper;
    @Resource
    private RoomOccupancyMapper auditOccupancyMapper;
    @Resource
    private BillItemMapper auditBillItemMapper;
    @Resource
    private ClockOrderMapper auditClockOrderMapper;
    @Resource
    private KaraokePlayRecordMapper auditPlayRecordMapper;
    @Resource
    private EdgeSyncService auditEdgeSyncService;

    /** 本次核对结果 */
    public record RunResult(LocalDate businessDate, int sessionsChecked, int powerIntervalsChecked, int clockOrdersChecked,
                            int songsChecked, List<AnomalyEventDO> anomalies) {
    }

    public RunResult run(LocalDate businessDate) {
        StoreDO store = auditClock.store();
        AuditClock.DayWindow window = AuditClock.window(store, businessDate);
        LocalDateTime now = auditClock.nowUtc();
        LocalDateTime horizon = now.isBefore(window.endUtc()) ? now : window.endUtc();
        int diffMinutes = moozuConfigService.getInt(AuditConfigKeys.POWER_DIFF_MINUTES);
        int noSessionMinutes = moozuConfigService.getInt(AuditConfigKeys.POWER_NO_SESSION_MINUTES);
        int highMinutes = moozuConfigService.getInt(AuditConfigKeys.POWER_NO_SESSION_HIGH_MINUTES);
        int songGrace = moozuConfigService.getInt(AuditConfigKeys.SONG_OUTSIDE_MINUTES);

        Set<Long> relayRooms = new HashSet<>();
        for (DeviceDO d : auditDeviceMapper.selectActiveByType(DeviceType.RELAY.name())) {
            if (d.getRoomId() != null) {
                relayRooms.add(d.getRoomId());
            }
        }
        List<RoomSessionDO> sessions = auditSessionMapper.selectList(RoomSessionDO::getBusinessDate, businessDate);
        int sessionsChecked = checkSessionPower(sessions, relayRooms, diffMinutes, now);
        int intervals = checkPowerWithoutSession(businessDate, noSessionMinutes, highMinutes, now, horizon);
        int orders = checkClockOrders(businessDate, now);
        int songs = checkSongs(businessDate, songGrace, now);
        checkOfflineReplay(businessDate, now);
        return new RunResult(businessDate, sessionsChecked, intervals, orders, songs,
                anomalyEventMapper.selectListByBusinessDate(businessDate, null, null));
    }

    // ==================== 1. 开台时长 vs 通电时长 ====================

    private int checkSessionPower(List<RoomSessionDO> sessions, Set<Long> relayRooms, int diffMinutes, LocalDateTime now) {
        int checked = 0;
        for (RoomSessionDO s : sessions) {
            if (!RoomSessionService.CLOSED.equals(s.getStatus()) && !RoomSessionService.CANCELLED.equals(s.getStatus())) {
                continue; // 并入的会话由目标会话一起核对；消费中 / 结账中的会话还没结束
            }
            List<Long> ids = new ArrayList<>(List.of(s.getId()));
            auditSessionMapper.selectListByMergedInto(s.getId()).forEach(m -> ids.add(m.getId()));
            List<RoomOccupancyDO> segments = auditOccupancyMapper.selectListBySessions(ids);
            if (segments.stream().noneMatch(seg -> relayRooms.contains(seg.getRoomId()))) {
                continue;
            }
            DevicePowerService.SessionPowerCheck chk = auditDevicePowerService.checkSession(s.getId());
            if (chk == null) {
                continue;
            }
            checked++;
            String level = AnomalyRules.sessionPowerLevel(chk.unpoweredSecondsInSession(), chk.poweredSecondsOutsideSession(),
                    diffMinutes);
            if (level == null) {
                continue;
            }
            Long room = segments.get(segments.size() - 1).getRoomId();
            String title = chk.poweredSecondsOutsideSession() > diffMinutes * 60L
                    ? String.format("开台前 / 关台后仍通电 %d 分钟（开台 %d 分钟）", chk.poweredSecondsOutsideSession() / 60, chk.openSeconds() / 60)
                    : String.format("开台 %d 分钟，会话内仅通电 %d 分钟", chk.openSeconds() / 60, chk.poweredSecondsInSession() / 60);
            Map<String, Object> evidence = new LinkedHashMap<>();
            evidence.put("sessionStatus", chk.status());
            evidence.put("openedAtUtc", String.valueOf(chk.openedAtUtc()));
            evidence.put("closedAtUtc", String.valueOf(chk.closedAtUtc()));
            evidence.put("openSeconds", chk.openSeconds());
            evidence.put("poweredSecondsInSession", chk.poweredSecondsInSession());
            evidence.put("poweredSecondsOutsideSession", chk.poweredSecondsOutsideSession());
            evidence.put("unpoweredSecondsInSession", chk.unpoweredSecondsInSession());
            evidence.put("thresholdMinutes", diffMinutes);
            evidence.put("intervalIds", chk.intervals().stream().map(DevicePowerIntervalDO::getId).toList());
            long minutes = Math.max(chk.poweredSecondsOutsideSession(), chk.unpoweredSecondsInSession()) / 60;
            upsert(s.getBusinessDate(), AnomalyEventDO.SESSION_POWER_MISMATCH, level, room, s.getId(), "SESSION", s.getId(),
                    title, evidence, 0, minutes, now);
        }
        return checked;
    }

    // ==================== 2. 通电无会话 ====================

    private int checkPowerWithoutSession(LocalDate businessDate, int noSessionMinutes, int highMinutes, LocalDateTime now,
                                         LocalDateTime horizon) {
        List<DevicePowerIntervalDO> intervals = auditDevicePowerService.listByDate(businessDate, null);
        for (DevicePowerIntervalDO i : intervals) {
            if (i.getSessionId() != null) {
                continue; // 通电时已有会话：超出会话的部分由"开台时长 vs 通电时长"核对
            }
            LocalDateTime end = i.getOffAtUtc() != null ? i.getOffAtUtc() : (horizon.isAfter(i.getOnAtUtc()) ? horizon : now);
            Span power = new Span(i.getOnAtUtc(), end);
            List<Span> occupied = auditOccupancyMapper.selectList(new LambdaQueryWrapperX<RoomOccupancyDO>()
                            .eq(RoomOccupancyDO::getRoomId, i.getRoomId())
                            .lt(RoomOccupancyDO::getStartAtUtc, end)
                            .and(w -> w.isNull(RoomOccupancyDO::getEndAtUtc).or().gt(RoomOccupancyDO::getEndAtUtc, i.getOnAtUtc())))
                    .stream().map(o -> new Span(o.getStartAtUtc(), o.getEndAtUtc() != null ? o.getEndAtUtc() : now)).toList();
            long uncovered = AnomalyRules.uncoveredSeconds(power, occupied);
            if (uncovered <= noSessionMinutes * 60L) {
                continue;
            }
            Map<String, Object> evidence = new LinkedHashMap<>();
            evidence.put("intervalId", i.getId());
            evidence.put("deviceId", i.getDeviceId());
            evidence.put("onAtUtc", String.valueOf(i.getOnAtUtc()));
            evidence.put("offAtUtc", String.valueOf(i.getOffAtUtc()));
            evidence.put("onDesired", i.getOnDesired());
            evidence.put("uncoveredSeconds", uncovered);
            evidence.put("thresholdMinutes", noSessionMinutes);
            upsert(businessDate, AnomalyEventDO.POWER_NO_SESSION, AnomalyRules.powerNoSessionLevel(uncovered, highMinutes),
                    i.getRoomId(), null, "POWER_INTERVAL", i.getId(),
                    String.format("包房通电 %d 分钟但没有开台会话%s", uncovered / 60, i.getOffAtUtc() == null ? "（仍在通电）" : ""),
                    evidence, 0, uncovered / 60, now);
        }
        return intervals.size();
    }

    // ==================== 3. 钟单 vs 账单服务明细 ====================

    private int checkClockOrders(LocalDate businessDate, LocalDateTime now) {
        List<ClockOrderDO> orders = auditClockOrderMapper.selectList(new LambdaQueryWrapperX<ClockOrderDO>()
                .eq(ClockOrderDO::getBusinessDate, businessDate).eq(ClockOrderDO::getStatus, ClockOrderDO.FINISHED));
        for (ClockOrderDO o : orders) {
            long amount = o.getBillAmount() != null ? o.getBillAmount() : 0;
            if (amount <= 0) {
                continue;
            }
            BillItemDO item = o.getBillItemId() != null ? auditBillItemMapper.selectById(o.getBillItemId()) : null;
            BillItemDO reversal = item != null ? auditBillItemMapper.selectByReversesItemId(item.getId()) : null;
            String problem;
            if (item == null) {
                problem = "已下钟但账单没有服务明细";
            } else if (reversal != null) {
                problem = "已下钟但账单服务明细已被冲销";
            } else if (item.getAmount() != amount) {
                problem = String.format("钟单金额 %d 与账单明细金额 %d 不一致", amount, item.getAmount());
            } else {
                continue;
            }
            Map<String, Object> evidence = new LinkedHashMap<>();
            evidence.put("orderId", o.getId());
            evidence.put("technicianId", o.getTechnicianId());
            evidence.put("itemName", o.getItemName());
            evidence.put("billedUnits", o.getBilledUnits());
            evidence.put("billAmount", amount);
            evidence.put("billItemId", o.getBillItemId());
            evidence.put("reversalItemId", reversal != null ? reversal.getId() : null);
            evidence.put("finishedAtUtc", String.valueOf(o.getFinishedAtUtc()));
            upsert(businessDate, AnomalyEventDO.CLOCK_NOT_BILLED, AnomalyEventDO.HIGH, o.getRoomId(), o.getSessionId(),
                    "CLOCK_ORDER", o.getId(), o.getItemName() + "：" + problem, evidence, amount,
                    o.getActualMinutes() != null ? o.getActualMinutes() : 0, now);
        }
        return orders.size();
    }

    // ==================== 4. 点歌记录 vs 开台 ====================

    private int checkSongs(LocalDate businessDate, int graceMinutes, LocalDateTime now) {
        List<KaraokePlayRecordDO> records = auditPlayRecordMapper.selectList(KaraokePlayRecordDO::getBusinessDate, businessDate);
        Map<Long, List<KaraokePlayRecordDO>> bySession = new LinkedHashMap<>();
        records.forEach(r -> bySession.computeIfAbsent(r.getSessionId(), k -> new ArrayList<>()).add(r));
        for (Map.Entry<Long, List<KaraokePlayRecordDO>> e : bySession.entrySet()) {
            RoomSessionDO session = e.getKey() != null ? auditSessionMapper.selectById(e.getKey()) : null;
            List<KaraokePlayRecordDO> bad;
            String reason;
            if (session == null) {
                bad = e.getValue();
                reason = "会话不存在";
            } else if (RoomSessionService.CANCELLED.equals(session.getStatus())) {
                bad = e.getValue();
                reason = "会话已误开台取消（不计费）";
            } else {
                bad = e.getValue().stream().filter(r -> AnomalyRules.songOutsideSession(r.getRequestedAtUtc(),
                        session.getOpenedAtUtc(), session.getClosedAtUtc(), graceMinutes)).toList();
                reason = "点歌时间在开台前 / 关台后";
            }
            if (bad.isEmpty()) {
                continue;
            }
            Map<String, Object> evidence = new LinkedHashMap<>();
            evidence.put("reason", reason);
            evidence.put("songCount", bad.size());
            evidence.put("songs", bad.stream().limit(20).map(r -> Map.of("title", String.valueOf(r.getSongTitle()),
                    "requestedAtUtc", String.valueOf(r.getRequestedAtUtc()))).toList());
            if (session != null) {
                evidence.put("sessionStatus", session.getStatus());
                evidence.put("openedAtUtc", String.valueOf(session.getOpenedAtUtc()));
                evidence.put("closedAtUtc", String.valueOf(session.getClosedAtUtc()));
            }
            evidence.put("graceMinutes", graceMinutes);
            String level = bad.size() >= 3 ? AnomalyEventDO.HIGH : AnomalyEventDO.MEDIUM;
            upsert(businessDate, AnomalyEventDO.SONG_NO_SESSION, level, bad.get(0).getRoomId(), e.getKey(), "SESSION",
                    e.getKey(), String.format("点歌 %d 首但无有效开台：%s", bad.size(), reason), evidence, 0, 0, now);
        }
        return records.size();
    }

    // ==================== 5. 断网收银重放 ====================

    /** 断网重放后需要店长核实的命令 → 异常事件（可单独调用、幂等） */
    public void checkOfflineReplay(LocalDate businessDate) {
        checkOfflineReplay(businessDate, auditClock.nowUtc());
    }

    private void checkOfflineReplay(LocalDate businessDate, LocalDateTime now) {
        for (EdgeSyncService.ReplayIssue i : auditEdgeSyncService.replayIssues(businessDate)) {
            List<RoomOccupancyDO> segments = i.sessionId() == null ? List.of()
                    : auditOccupancyMapper.selectListBySessions(List.of(i.sessionId()));
            Long room = segments.isEmpty() ? null : segments.get(segments.size() - 1).getRoomId();
            long amount = i.cash() > 0 ? i.cash() : Math.abs(i.diff());
            String title = i.cash() > 0 ? "断网时已收现金 " + i.cash() + " 未能入账"
                    : i.rejected() ? "断网时的操作未能补录（" + i.commandType() + "）"
                    : "断网收银金额与云端不一致（" + i.commandType() + "）";
            Map<String, Object> evidence = new LinkedHashMap<>();
            evidence.put("commandLogId", i.logId());
            evidence.put("commandType", i.commandType());
            evidence.put("occurredAtUtc", String.valueOf(i.occurredAtUtc()));
            evidence.put("cashNotBooked", i.cash());
            evidence.put("storeMinusCloud", i.diff());
            evidence.put("message", i.msg());
            upsert(businessDate, i.rejected() ? AnomalyEventDO.OFFLINE_REJECTED : AnomalyEventDO.OFFLINE_MISMATCH,
                    i.rejected() && i.cash() == 0 ? AnomalyEventDO.MEDIUM : AnomalyEventDO.HIGH, room, i.sessionId(),
                    "EDGE_COMMAND", i.logId(), title + "：" + i.msg(), evidence, amount, 0, now);
        }
    }

    // ==================== 写入 / 处理 ====================

    private void upsert(LocalDate businessDate, String type, String level, Long roomId, Long sessionId, String refType,
                        Long refId, String title, Map<String, Object> evidence, long amount, long minutes, LocalDateTime now) {
        String dedup = type + ":" + refType + ":" + refId;
        String json = JsonUtils.toJsonString(evidence);
        AnomalyEventDO existing = anomalyEventMapper.selectByDedupKey(dedup);
        if (existing != null) {
            anomalyEventMapper.refresh(existing.getId(), level, title, json, amount, minutes, now);
            return;
        }
        AnomalyEventDO e = new AnomalyEventDO();
        e.setBusinessDate(businessDate);
        e.setAnomalyType(type);
        e.setLevel(level);
        e.setRoomId(roomId);
        e.setSessionId(sessionId);
        e.setRefType(refType);
        e.setRefId(refId);
        e.setDedupKey(dedup);
        e.setTitle(title.length() > 255 ? title.substring(0, 255) : title);
        e.setEvidence(json);
        e.setAmount(amount);
        e.setMinutes(minutes);
        e.setStatus(AnomalyEventDO.OPEN);
        e.setDetectedAtUtc(now);
        e.setLastDetectedAtUtc(now);
        try {
            anomalyEventMapper.insert(e);
        } catch (DuplicateKeyException dup) {
            AnomalyEventDO winner = anomalyEventMapper.selectByDedupKey(dedup);
            if (winner != null) {
                anomalyEventMapper.refresh(winner.getId(), level, title, json, amount, minutes, now);
            }
        }
    }

    public List<AnomalyEventDO> list(LocalDate businessDate, String type, String status) {
        return anomalyEventMapper.selectListByBusinessDate(businessDate, type, status);
    }

    public AnomalyEventDO handle(Long id, String status, String note, Long handler) {
        if (!AnomalyEventDO.HANDLED_STATUSES.contains(status) && !AnomalyEventDO.OPEN.equals(status)) {
            throw exception(ANOMALY_STATUS_INVALID, status);
        }
        if (anomalyEventMapper.selectById(id) == null) {
            throw exception(ANOMALY_NOT_EXISTS);
        }
        anomalyEventMapper.handle(id, status, handler, auditClock.nowUtc(), note);
        return anomalyEventMapper.selectById(id);
    }

}
