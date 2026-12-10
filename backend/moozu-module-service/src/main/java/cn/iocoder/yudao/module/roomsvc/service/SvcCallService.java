package cn.iocoder.yudao.module.roomsvc.service;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.module.roomsvc.dal.dataobject.SvcCallDO;
import cn.iocoder.yudao.module.roomsvc.dal.mysql.SvcCallMapper;
import cn.iocoder.yudao.module.roomsvc.framework.SvcConfigKeys;
import cn.iocoder.yudao.module.store.service.config.MoozuConfigService;
import cn.iocoder.yudao.module.trade.dal.dataobject.RoomSessionDO;
import cn.iocoder.yudao.module.trade.service.bill.BillService;
import jakarta.annotation.Resource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.roomsvc.enums.SvcErrorCodes.*;

/**
 * 呼叫服务（门店级）：顾客扫码呼叫 / 员工代登记 → 门店呼叫列表 → 接单 → 完成。
 * 同一会话同一类型同时只有一个未完成的呼叫（连按返回同一条，部分唯一索引兜底）。
 * 超时（service.call.timeoutMinutes 未接单）只打标记，查询列表 / 房态时惰性收敛；房态叠加标记 CALL / CALL_TIMEOUT。
 */
@Service
public class SvcCallService {

    @Resource
    private SvcCallMapper svcCallMapper;
    @Resource
    private SvcSessionResolver svcSessionResolver;
    @Resource
    private SvcContext svcContext;
    @Resource
    private MoozuConfigService configService;
    @Resource
    private BillService billService;

    public SvcCallDO create(Long sessionId, String callType, String note, String channel) {
        String type = StrUtil.blankToDefault(callType, "").toUpperCase();
        if (!SvcCallDO.TYPES.contains(type)) {
            throw exception(CALL_TYPE_INVALID, callType);
        }
        RoomSessionDO billing = svcSessionResolver.openBillingSession(sessionId);
        if (billing == null) {
            throw exception(SESSION_NOT_OPEN);
        }
        SvcCallDO active = svcCallMapper.selectActive(sessionId, type);
        if (active != null) {
            return active;
        }
        Long roomId = svcSessionResolver.currentRoomId(sessionId);
        if (roomId == null) {
            throw exception(SESSION_NOT_OPEN);
        }
        SvcCallDO call = new SvcCallDO();
        call.setSessionId(sessionId);
        call.setRoomId(roomId);
        call.setCallType(type);
        call.setNote(StrUtil.trimToNull(StrUtil.maxLength(StrUtil.blankToDefault(note, ""), 200)));
        call.setChannel(channel);
        call.setStatus(SvcCallDO.PENDING);
        call.setTimedOut(false);
        call.setBusinessDate(billService.getBillBySession(billing.getId()).getBusinessDate());
        call.setCreatedAtUtc(svcContext.nowUtc());
        try {
            svcCallMapper.insert(call);
        } catch (DuplicateKeyException e) {
            SvcCallDO winner = svcCallMapper.selectActive(sessionId, type);
            if (winner != null) {
                return winner;
            }
            throw e;
        }
        return svcCallMapper.selectById(call.getId());
    }

    /** 超时标记收敛（惰性）：返回本次新标记的条数 */
    public int refreshTimeouts() {
        LocalDateTime deadline = svcContext.nowUtc().minusMinutes(configService.getInt(SvcConfigKeys.CALL_TIMEOUT_MINUTES));
        return svcCallMapper.markTimedOut(deadline);
    }

    /** 门店未完成呼叫（先收敛超时标记） */
    public List<SvcCallDO> activeList() {
        refreshTimeouts();
        return svcCallMapper.selectActiveList();
    }

    public List<SvcCallDO> listByBusinessDate(LocalDate businessDate) {
        refreshTimeouts();
        return svcCallMapper.selectListByBusinessDate(businessDate);
    }

    public List<SvcCallDO> listBySession(Long sessionId) {
        refreshTimeouts();
        return svcCallMapper.selectListBySessionIds(List.of(sessionId));
    }

    public SvcCallDO accept(Long id, Long userId) {
        SvcCallDO call = validate(id);
        if (SvcCallDO.ACCEPTED.equals(call.getStatus()) && userId.equals(call.getAcceptedBy())) {
            return call;
        }
        if (svcCallMapper.accept(id, svcContext.nowUtc(), userId) != 1) {
            throw exception(CALL_STATUS_INVALID, svcCallMapper.selectById(id).getStatus(), "接单");
        }
        return svcCallMapper.selectById(id);
    }

    public SvcCallDO done(Long id, Long userId) {
        SvcCallDO call = validate(id);
        if (SvcCallDO.DONE.equals(call.getStatus())) {
            return call;
        }
        if (svcCallMapper.done(id, svcContext.nowUtc(), userId) != 1) {
            throw exception(CALL_STATUS_INVALID, svcCallMapper.selectById(id).getStatus(), "完成");
        }
        return svcCallMapper.selectById(id);
    }

    /** 顾客撤回（只能撤回待接单的、自己会话的） */
    public SvcCallDO cancelByGuest(Long id, Long sessionId) {
        SvcCallDO call = validate(id);
        if (!call.getSessionId().equals(sessionId)) {
            throw exception(CALL_NOT_EXISTS);
        }
        if (SvcCallDO.CANCELLED.equals(call.getStatus())) {
            return call;
        }
        if (svcCallMapper.cancel(id, svcContext.nowUtc()) != 1) {
            throw exception(CALL_STATUS_INVALID, svcCallMapper.selectById(id).getStatus(), "撤回");
        }
        return svcCallMapper.selectById(id);
    }

    private SvcCallDO validate(Long id) {
        SvcCallDO call = svcCallMapper.selectById(id);
        if (call == null) {
            throw exception(CALL_NOT_EXISTS);
        }
        return call;
    }

}
