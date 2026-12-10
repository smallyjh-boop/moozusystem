package cn.iocoder.yudao.module.device.service;

import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.module.device.dal.dataobject.DeviceDO;
import cn.iocoder.yudao.module.device.dal.dataobject.DevicePowerIntervalDO;
import cn.iocoder.yudao.module.device.dal.mysql.DevicePowerIntervalMapper;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.RoomOccupancyDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.RoomSessionDO;
import cn.iocoder.yudao.module.trade.dal.mysql.RoomOccupancyMapper;
import cn.iocoder.yudao.module.trade.dal.mysql.RoomSessionMapper;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.*;

/**
 * 包房通电区间（防飞单"开台时长 vs 通电时长"核对的数据来源）。门店级。
 *
 * 写入时机：继电器（或代管它的网关）上报 power 状态，与影子更新同一事务、同一把影子行锁：
 * 上报通电且没有未结束区间 → 开区间；上报断电且有未结束区间 → 关区间。重复上报幂等；
 * 唯一索引（每个继电器最多一个未结束区间）兜底并发。
 */
@Slf4j
@Service
public class DevicePowerService {

    /** 核对时在会话前后各看这么久，发现"开台前先通电 / 关台后仍通电" */
    static final Duration CHECK_MARGIN = Duration.ofHours(1);

    @Resource
    private DevicePowerIntervalMapper intervalMapper;
    @Resource
    private RoomOccupancyMapper occupancyMapper;
    @Resource
    private RoomSessionMapper sessionMapper;
    @Resource
    private DeviceStoreClock clock;

    void onPowerReported(DeviceDO relay, boolean on, LocalDateTime atUtc, boolean desiredOn) {
        if (relay.getRoomId() == null) {
            log.warn("[device] 继电器 {} 未绑定包房，不记通电区间", relay.getDeviceCode());
            return;
        }
        DevicePowerIntervalDO open = intervalMapper.selectOpenByDevice(relay.getId());
        if (on) {
            if (open != null) {
                return;
            }
            StoreDO store = clock.store(StoreContextHolder.getRequiredStoreId());
            RoomOccupancyDO occ = occupancyMapper.selectOne(RoomOccupancyDO::getActiveRoomId, relay.getRoomId());
            DevicePowerIntervalDO interval = new DevicePowerIntervalDO();
            interval.setDeviceId(relay.getId());
            interval.setRoomId(relay.getRoomId());
            interval.setSessionId(occ != null ? occ.getSessionId() : null);
            interval.setBusinessDate(clock.businessDate(store, atUtc.toInstant(ZoneOffset.UTC)));
            interval.setOnAtUtc(atUtc);
            interval.setOnDesired(desiredOn);
            intervalMapper.insert(interval);
            if (!desiredOn) {
                log.warn("[device] 包房 {} 继电器 {} 通电但云端期望为断电（手动合闸？），进防飞单核对", relay.getRoomId(),
                        relay.getDeviceCode());
            }
        } else if (open != null) {
            LocalDateTime off = atUtc.isBefore(open.getOnAtUtc()) ? open.getOnAtUtc() : atUtc;
            intervalMapper.close(open.getId(), off, Duration.between(open.getOnAtUtc(), off).getSeconds());
        }
    }

    public List<DevicePowerIntervalDO> listByDate(LocalDate businessDate, Long roomId) {
        return intervalMapper.selectListByDate(businessDate, roomId);
    }

    /** 开台时长 vs 通电时长 */
    public record SessionPowerCheck(Long sessionId, String status, LocalDateTime openedAtUtc, LocalDateTime closedAtUtc,
                                    long openSeconds, long poweredSecondsInSession, long poweredSecondsOutsideSession,
                                    long unpoweredSecondsInSession, List<DevicePowerIntervalDO> intervals) {
    }

    /**
     * 核对一个会话（含并入的会话）：会话各占用段内的通电秒数、会话前后 1 小时内不在占用段的通电秒数（可疑：开台前先通电、关台后仍通电）。
     */
    public SessionPowerCheck checkSession(Long sessionId) {
        RoomSessionDO session = sessionMapper.selectById(sessionId);
        if (session == null) {
            return null;
        }
        LocalDateTime now = clock.nowUtc();
        LocalDateTime end = session.getClosedAtUtc() != null ? session.getClosedAtUtc() : now;
        List<Long> ids = new ArrayList<>(List.of(sessionId));
        sessionMapper.selectListByMergedInto(sessionId).forEach(s -> ids.add(s.getId()));
        List<RoomOccupancyDO> segments = occupancyMapper.selectListBySessions(ids);
        Set<Long> rooms = new LinkedHashSet<>();
        segments.forEach(s -> rooms.add(s.getRoomId()));
        LocalDateTime from = session.getOpenedAtUtc().minus(CHECK_MARGIN);
        LocalDateTime to = end.plus(CHECK_MARGIN);
        List<DevicePowerIntervalDO> intervals = intervalMapper.selectListOverlapping(rooms, from, to);
        long inSession = 0;
        long total = 0;
        for (DevicePowerIntervalDO i : intervals) {
            LocalDateTime iOn = max(i.getOnAtUtc(), from);
            LocalDateTime iOff = min(i.getOffAtUtc() != null ? i.getOffAtUtc() : now, to);
            total += seconds(iOn, iOff);
            for (RoomOccupancyDO seg : segments) {
                if (!seg.getRoomId().equals(i.getRoomId())) {
                    continue;
                }
                LocalDateTime sEnd = seg.getEndAtUtc() != null ? seg.getEndAtUtc() : end;
                inSession += seconds(max(iOn, seg.getStartAtUtc()), min(iOff, sEnd));
            }
        }
        long open = seconds(session.getOpenedAtUtc(), end);
        return new SessionPowerCheck(sessionId, session.getStatus(), session.getOpenedAtUtc(), session.getClosedAtUtc(),
                open, inSession, total - inSession, Math.max(0, open - inSession), intervals);
    }

    private static long seconds(LocalDateTime a, LocalDateTime b) {
        return b.isAfter(a) ? Duration.between(a, b).getSeconds() : 0;
    }

    private static LocalDateTime max(LocalDateTime a, LocalDateTime b) {
        return a.isAfter(b) ? a : b;
    }

    private static LocalDateTime min(LocalDateTime a, LocalDateTime b) {
        return a.isBefore(b) ? a : b;
    }

    /** 包房当前是否被占用（继电器期望通电的依据） */
    public boolean roomOccupied(Long roomId) {
        return occupancyMapper.selectCount(RoomOccupancyDO::getActiveRoomId, roomId) > 0;
    }

    /** 本店当前被占用的包房 */
    public Set<Long> occupiedRooms() {
        Set<Long> out = new HashSet<>();
        occupancyMapper.selectList(new cn.iocoder.yudao.framework.mybatis.core.query.LambdaQueryWrapperX<RoomOccupancyDO>()
                .isNotNull(RoomOccupancyDO::getActiveRoomId)).forEach(o -> out.add(o.getRoomId()));
        return out;
    }

}
