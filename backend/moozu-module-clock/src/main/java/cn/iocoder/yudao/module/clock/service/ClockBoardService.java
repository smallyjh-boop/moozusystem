package cn.iocoder.yudao.module.clock.service;

import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.framework.common.util.object.BeanUtils;
import cn.iocoder.yudao.module.clock.controller.admin.vo.ClockOrderPageItemVO;
import cn.iocoder.yudao.module.clock.controller.admin.vo.ClockOrderPageReqVO;
import cn.iocoder.yudao.module.clock.dal.dataobject.*;
import cn.iocoder.yudao.module.clock.enums.ClockErrorCodes;
import cn.iocoder.yudao.module.clock.dal.mysql.ClockAuditMapper;
import cn.iocoder.yudao.module.clock.dal.mysql.ClockCommissionMapper;
import cn.iocoder.yudao.module.clock.dal.mysql.ClockExtensionMapper;
import cn.iocoder.yudao.module.clock.dal.mysql.ClockOrderMapper;
import cn.iocoder.yudao.module.store.dal.dataobject.RoomDO;
import cn.iocoder.yudao.module.store.dal.mysql.RoomMapper;
import jakarta.annotation.Resource;
import lombok.Data;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;

/** 钟房看板、技师端"我的"查询、业绩与提成（门店级，只读） */
@Service
public class ClockBoardService {

    private static final List<String> STATUS_ORDER = List.of(RotationDO.IDLE, RotationDO.BUSY, RotationDO.RESTING, RotationDO.OFF);

    @Resource
    private RotationService rotationService;
    @Resource
    private TechnicianService technicianService;
    @Resource
    private ClockOrderMapper orderMapper;
    @Resource
    private ClockExtensionMapper extensionMapper;
    @Resource
    private ClockCommissionMapper commissionMapper;
    @Resource
    private ClockAuditMapper auditMapper;
    @Resource
    private ClockContext ctx;
    @Resource
    private RoomMapper roomMapper;

    /**
     * 钟单分页（当前门店）：营业日区间、技师、状态、包房筛选，附技师工号 / 姓名与房号。
     * status 传 ACTIVE 表示进行中（已派 + 上钟中）。
     */
    public PageResult<ClockOrderPageItemVO> orderPage(ClockOrderPageReqVO req) {
        Collection<String> statuses = null;
        if (req.getStatus() != null && !req.getStatus().isBlank()) {
            String s = req.getStatus().trim().toUpperCase(Locale.ROOT);
            if ("ACTIVE".equals(s)) {
                statuses = ClockOrderDO.ACTIVE;
            } else if (Set.of(ClockOrderDO.DISPATCHED, ClockOrderDO.IN_SERVICE, ClockOrderDO.FINISHED,
                    ClockOrderDO.CANCELLED).contains(s)) {
                statuses = List.of(s);
            } else {
                throw exception(ClockErrorCodes.ORDER_STATUS_FILTER_INVALID, req.getStatus());
            }
        }
        PageResult<ClockOrderDO> page = orderMapper.selectPage(req, req.getBusinessDateFrom(), req.getBusinessDateTo(),
                req.getTechnicianId(), statuses, req.getRoomId());
        if (page.getList().isEmpty()) {
            return new PageResult<>(List.of(), page.getTotal());
        }
        Map<Long, TechnicianDO> techs = technicianService.mapByIds(
                page.getList().stream().map(ClockOrderDO::getTechnicianId).collect(Collectors.toSet()));
        Map<Long, RoomDO> rooms = roomMapper.selectByIds(
                        page.getList().stream().map(ClockOrderDO::getRoomId).collect(Collectors.toSet()))
                .stream().collect(Collectors.toMap(RoomDO::getId, Function.identity()));
        List<ClockOrderPageItemVO> items = new ArrayList<>(page.getList().size());
        for (ClockOrderDO order : page.getList()) {
            ClockOrderPageItemVO vo = BeanUtils.toBean(order, ClockOrderPageItemVO.class);
            TechnicianDO tech = techs.get(order.getTechnicianId());
            if (tech != null) {
                vo.setTechNo(tech.getTechNo());
                vo.setTechnicianName(tech.getName());
            }
            RoomDO room = rooms.get(order.getRoomId());
            if (room != null) {
                vo.setRoomNo(room.getRoomNo());
            }
            items.add(vo);
        }
        return new PageResult<>(items, page.getTotal());
    }

    /** 看板上的一个技师 */
    @Data
    public static class BoardEntry {
        private Long technicianId;
        private String techNo;
        private String name;
        private String level;
        /** IDLE / BUSY / RESTING / OFF */
        private String workStatus;
        /** 空闲时的派钟顺序（从 1 开始） */
        private Integer queuePosition;
        private LocalDateTime queueAtUtc;
        private LocalDateTime lastEndAtUtc;
        private CurrentClock currentClock;
    }

    /** 进行中的钟 */
    @Data
    public static class CurrentClock {
        private Long orderId;
        private Long sessionId;
        private Long roomId;
        /** 包房号 / 包房名（技师端显示，moozu-module-app 追加） */
        private String roomNo;
        private String roomName;
        private Long seatId;
        private String itemName;
        private String status;
        private String dispatchType;
        private Integer extensionUnits;
        private LocalDateTime dispatchedAtUtc;
        private LocalDateTime startedAtUtc;
        private LocalDateTime plannedEndAtUtc;
        /** 剩余秒数（未上钟为空；超时为负） */
        private Long remainingSeconds;
        /** 是否有待顾客确认的加钟 */
        private boolean pendingExtension;
    }

    /** 钟房看板：每个技师的状态、当前钟剩余时间、排队顺序。排序：空闲按派钟顺序 → 上钟中 → 休息 → 下班 */
    public List<BoardEntry> board() {
        List<RotationDO> rotations = rotationService.listAll();
        Map<Long, TechnicianDO> techs = technicianService.mapByIds(rotations.stream().map(RotationDO::getTechnicianId).toList());
        Map<Long, Integer> positions = new HashMap<>();
        List<RotationStrategy.Candidate> queue = rotationService.idleQueue();
        for (int i = 0; i < queue.size(); i++) {
            positions.put(queue.get(i).technicianId(), i + 1);
        }
        Map<Long, ClockOrderDO> active = orderMapper.selectActiveList().stream()
                .collect(Collectors.toMap(ClockOrderDO::getTechnicianId, Function.identity(), (a, b) -> a));
        LocalDateTime now = ctx.nowUtc();
        List<BoardEntry> entries = new ArrayList<>();
        for (RotationDO r : rotations) {
            TechnicianDO t = techs.get(r.getTechnicianId());
            if (t == null) {
                continue;
            }
            BoardEntry e = new BoardEntry();
            e.setTechnicianId(t.getId());
            e.setTechNo(t.getTechNo());
            e.setName(t.getName());
            e.setLevel(t.getLevel());
            e.setWorkStatus(r.getWorkStatus());
            e.setQueuePosition(positions.get(t.getId()));
            e.setQueueAtUtc(r.getQueueAtUtc());
            e.setLastEndAtUtc(r.getLastEndAtUtc());
            ClockOrderDO o = active.get(t.getId());
            if (o != null) {
                e.setCurrentClock(current(o, now));
            }
            entries.add(e);
        }
        entries.sort(Comparator.<BoardEntry>comparingInt(e -> STATUS_ORDER.indexOf(e.getWorkStatus()))
                .thenComparing(e -> e.getQueuePosition() == null ? Integer.MAX_VALUE : e.getQueuePosition())
                .thenComparing(BoardEntry::getTechNo));
        return entries;
    }

    public CurrentClock current(ClockOrderDO o, LocalDateTime now) {
        CurrentClock c = new CurrentClock();
        c.setOrderId(o.getId());
        c.setSessionId(o.getSessionId());
        c.setRoomId(o.getRoomId());
        RoomDO room = o.getRoomId() == null ? null : roomMapper.selectById(o.getRoomId());
        if (room != null) {
            c.setRoomNo(room.getRoomNo());
            c.setRoomName(room.getName());
        }
        c.setSeatId(o.getSeatId());
        c.setItemName(o.getItemName());
        c.setStatus(o.getStatus());
        c.setDispatchType(o.getDispatchType());
        c.setExtensionUnits(o.getExtensionUnits());
        c.setDispatchedAtUtc(o.getDispatchedAtUtc());
        c.setStartedAtUtc(o.getStartedAtUtc());
        c.setPlannedEndAtUtc(o.getPlannedEndAtUtc());
        if (o.getPlannedEndAtUtc() != null) {
            c.setRemainingSeconds(Duration.between(now, o.getPlannedEndAtUtc()).getSeconds());
        }
        c.setPendingExtension(extensionMapper.selectPendingListByOrderId(o.getId()).stream()
                .anyMatch(x -> now.isBefore(x.getExpiresAtUtc())));
        return c;
    }

    // ==================== 技师端 ====================

    /** 我的状态：工作状态、排队位置、当前钟 */
    @Data
    public static class MyStatus {
        private Long technicianId;
        private String techNo;
        private String workStatus;
        private Integer queuePosition;
        private Integer idleCount;
        private CurrentClock currentClock;
    }

    public MyStatus myStatus(TechnicianDO me) {
        MyStatus s = new MyStatus();
        s.setTechnicianId(me.getId());
        s.setTechNo(me.getTechNo());
        RotationDO r = rotationService.get(me.getId());
        s.setWorkStatus(r == null ? RotationDO.OFF : r.getWorkStatus());
        List<RotationStrategy.Candidate> queue = rotationService.idleQueue();
        s.setIdleCount(queue.size());
        for (int i = 0; i < queue.size(); i++) {
            if (queue.get(i).technicianId().equals(me.getId())) {
                s.setQueuePosition(i + 1);
            }
        }
        ClockOrderDO o = orderMapper.selectActiveByTechnicianId(me.getId());
        if (o != null) {
            s.setCurrentClock(current(o, ctx.nowUtc()));
        }
        return s;
    }

    /** 业绩（本门店）：钟数、项目金额、提成 */
    @Data
    public static class Performance {
        private LocalDate from;
        private LocalDate to;
        private int clocks;
        private int requestedClocks;
        private long itemAmount;
        private long commission;
        private String currency;
    }

    @Data
    public static class MyPerformance {
        private Performance today;
        private Performance month;
    }

    public MyPerformance myPerformance(Long technicianId) {
        LocalDate today = ctx.businessDate();
        MyPerformance p = new MyPerformance();
        p.setToday(performance(technicianId, today, today));
        p.setMonth(performance(technicianId, today.withDayOfMonth(1), today));
        return p;
    }

    public Performance performance(Long technicianId, LocalDate from, LocalDate to) {
        Performance p = new Performance();
        p.setFrom(from);
        p.setTo(to);
        p.setCurrency(ctx.store().getCurrency());
        for (ClockCommissionDO c : commissionMapper.selectListByTechnician(technicianId, from, to)) {
            p.setClocks(p.getClocks() + 1);
            if (Boolean.TRUE.equals(c.getRequested())) {
                p.setRequestedClocks(p.getRequestedClocks() + 1);
            }
            p.setItemAmount(Math.addExact(p.getItemAmount(), c.getItemAmount()));
            p.setCommission(Math.addExact(p.getCommission(), c.getCommissionAmount()));
        }
        return p;
    }

    // ==================== 管理查询 ====================

    public List<ClockCommissionDO> commissions(LocalDate businessDate) {
        return commissionMapper.selectListByBusinessDate(businessDate);
    }

    public List<ClockAuditDO> audits(LocalDate businessDate) {
        return auditMapper.selectListByBusinessDate(businessDate);
    }

    public List<ClockAuditDO> auditsByOrder(Long orderId) {
        return auditMapper.selectListByOrderId(orderId);
    }

}
