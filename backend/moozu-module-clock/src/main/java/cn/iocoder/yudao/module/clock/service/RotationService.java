package cn.iocoder.yudao.module.clock.service;

import cn.iocoder.yudao.module.clock.dal.dataobject.ClockOrderDO;
import cn.iocoder.yudao.module.clock.dal.dataobject.ClockQueueDO;
import cn.iocoder.yudao.module.clock.dal.dataobject.RotationDO;
import cn.iocoder.yudao.module.clock.dal.dataobject.TechnicianDO;
import cn.iocoder.yudao.module.clock.dal.mysql.ClockOrderMapper;
import cn.iocoder.yudao.module.clock.dal.mysql.ClockQueueMapper;
import cn.iocoder.yudao.module.clock.dal.mysql.RotationMapper;
import cn.iocoder.yudao.module.clock.framework.ClockConfigKeys;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreStaffDO;
import cn.iocoder.yudao.module.store.dal.mysql.StoreStaffMapper;
import cn.iocoder.yudao.module.store.enums.StaffRoleEnum;
import cn.iocoder.yudao.module.store.service.config.MoozuConfigService;
import jakarta.annotation.Resource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.clock.enums.ClockErrorCodes.*;

/**
 * 技师在店工作状态与轮钟队列（门店级）：上班签到 → 空闲排队 → 派钟上钟 → 下钟回到队列；休息 / 下班离开队列。
 */
@Service
public class RotationService {

    @Resource
    private RotationMapper rotationMapper;
    @Resource
    private ClockQueueMapper queueMapper;
    @Resource
    private ClockOrderMapper orderMapper;
    @Resource
    private StoreStaffMapper staffMapper;
    @Resource
    private TechnicianService technicianService;
    @Resource
    private MoozuConfigService configService;
    @Resource
    private ClockContext ctx;
    @Resource
    private TransactionTemplate transactionTemplate;

    // ==================== 上班 / 休息 / 下班 ====================

    /**
     * 设置工作状态：IDLE（上班签到 / 休息回来，进入队尾）、RESTING（休息，离开队列）、OFF（下班）。上钟中不能切换。
     * 同一技师同一时刻只能在一家门店上班（数据库部分唯一索引兜底）。
     */
    public RotationDO setWorkStatus(Long technicianId, String target) {
        if (!Set.of(RotationDO.IDLE, RotationDO.RESTING, RotationDO.OFF).contains(target)) {
            throw exception(WORK_STATUS_INVALID, target);
        }
        TechnicianDO technician = technicianService.validateActive(technicianId);
        LocalDateTime now = ctx.nowUtc();
        RotationDO rotation = rotationMapper.selectByTechnicianId(technicianId);
        if (rotation == null) {
            if (RotationDO.OFF.equals(target)) {
                throw exception(TECHNICIAN_NOT_CHECKED_IN);
            }
            validateStoreTechnician(technician);
            ensureQueue();
            RotationDO row = new RotationDO();
            row.setTechnicianId(technicianId);
            row.setWorkStatus(target);
            row.setQueueAtUtc(now);
            row.setCheckedInAtUtc(now);
            try {
                rotationMapper.insert(row);
            } catch (DuplicateKeyException e) {
                throw exception(TECHNICIAN_ON_DUTY_ELSEWHERE);
            }
            return rotationMapper.selectById(row.getId());
        }
        String from = rotation.getWorkStatus();
        if (RotationDO.BUSY.equals(from)) {
            throw exception(TECHNICIAN_BUSY);
        }
        if (from.equals(target)) {
            return rotation;
        }
        if (RotationDO.OFF.equals(from)) {
            validateStoreTechnician(technician);
            ensureQueue();
        }
        // 下班 → 上班：重新签到；休息 → 回来：按 clock.rest.returnPosition 排到队尾（默认）或回到休息前的位置
        LocalDateTime checkedIn = RotationDO.OFF.equals(from) ? now : null;
        LocalDateTime queueAt = queueAtOnStatusChange(rotation, from, target,
                configService.getEnum(ClockConfigKeys.REST_RETURN_POSITION, ClockConfigKeys.RestReturnPosition.class), now);
        try {
            if (rotationMapper.changeStatus(rotation.getId(), from, target, queueAt, checkedIn) != 1) {
                throw exception(TECHNICIAN_BUSY);
            }
        } catch (DataIntegrityViolationException e) {
            throw exception(TECHNICIAN_ON_DUTY_ELSEWHERE);
        }
        return rotationMapper.selectById(rotation.getId());
    }

    /**
     * 切换工作状态后的排队时间：去休息时保留原排队时间（休息中不在队列里，只为回来时能回原位）；
     * 休息回来按配置 TAIL 排到队尾、KEEP 回到休息前的位置；其余切换（签到、下班）排到队尾。
     */
    static LocalDateTime queueAtOnStatusChange(RotationDO rotation, String from, String target,
                                               ClockConfigKeys.RestReturnPosition restReturn, LocalDateTime now) {
        if (RotationDO.RESTING.equals(target) && rotation.getQueueAtUtc() != null) {
            return rotation.getQueueAtUtc();
        }
        if (RotationDO.RESTING.equals(from) && RotationDO.IDLE.equals(target)
                && restReturn == ClockConfigKeys.RestReturnPosition.KEEP && rotation.getQueueAtUtc() != null) {
            return rotation.getQueueAtUtc();
        }
        return now;
    }

    /** 技师必须是本门店有效的 TECHNICIAN 岗位员工 */
    private void validateStoreTechnician(TechnicianDO technician) {
        StoreStaffDO staff = staffMapper.selectByUserId(technician.getUserId());
        LocalDateTime now = LocalDateTime.now();
        boolean ok = staff != null && StaffRoleEnum.TECHNICIAN.name().equals(staff.getStaffRole())
                && staff.getStatus() != null && staff.getStatus() == 0
                && (staff.getValidFrom() == null || !now.isBefore(staff.getValidFrom()))
                && (staff.getValidTo() == null || now.isBefore(staff.getValidTo()));
        if (!ok) {
            throw exception(TECHNICIAN_NOT_STORE_STAFF);
        }
    }

    /** 本门店的派钟锁行（每店一行），单独事务创建，并发创建时唯一索引兜底 */
    public void ensureQueue() {
        if (queueMapper.selectForStore() != null) {
            return;
        }
        try {
            transactionTemplate.executeWithoutResult(status -> {
                ClockQueueDO q = new ClockQueueDO();
                q.setDispatchSeq(0L);
                queueMapper.insert(q);
            });
        } catch (DuplicateKeyException ignored) {
            // 别的请求已经建好
        }
    }

    // ==================== 队列顺序 ====================

    /** 当前空闲技师的派钟顺序（按门店配置的策略） */
    public List<RotationStrategy.Candidate> idleQueue() {
        List<RotationDO> idle = rotationMapper.selectListByStatus(RotationDO.IDLE);
        Map<Long, TechnicianDO> techs = technicianService.mapByIds(idle.stream().map(RotationDO::getTechnicianId).toList());
        List<RotationStrategy.Candidate> candidates = idle.stream()
                .filter(r -> techs.containsKey(r.getTechnicianId()) && techs.get(r.getTechnicianId()).getStatus() == 0)
                .map(r -> new RotationStrategy.Candidate(r.getTechnicianId(), techs.get(r.getTechnicianId()).getTechNo(),
                        r.getQueueAtUtc()))
                .toList();
        RotationStrategy strategy = configService.getEnum(ClockConfigKeys.ROTATION_STRATEGY, RotationStrategy.class);
        Map<Long, Integer> clocksToday = strategy == RotationStrategy.LEAST_CLOCKS_TODAY ? clocksOn(ctx.businessDate())
                : Map.of();
        return strategy.order(candidates, clocksToday);
    }

    /** 某营业日每个技师的钟数（未取消） */
    private Map<Long, Integer> clocksOn(LocalDate businessDate) {
        return orderMapper.selectNotCancelledByBusinessDate(businessDate).stream()
                .collect(Collectors.groupingBy(ClockOrderDO::getTechnicianId, Collectors.summingInt(o -> 1)));
    }

    /** 排队位置（从 1 开始）；不空闲时返回 null */
    public Integer positionOf(Long technicianId) {
        List<RotationStrategy.Candidate> queue = idleQueue();
        for (int i = 0; i < queue.size(); i++) {
            if (queue.get(i).technicianId().equals(technicianId)) {
                return i + 1;
            }
        }
        return null;
    }

    public RotationDO get(Long technicianId) {
        return rotationMapper.selectByTechnicianId(technicianId);
    }

    public List<RotationDO> listAll() {
        return rotationMapper.selectList();
    }

}
