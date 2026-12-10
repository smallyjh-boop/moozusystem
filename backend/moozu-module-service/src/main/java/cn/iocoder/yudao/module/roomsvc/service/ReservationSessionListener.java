package cn.iocoder.yudao.module.roomsvc.service;

import cn.iocoder.yudao.framework.store.core.util.StoreUtils;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.module.roomsvc.dal.mysql.ReservationMapper;
import cn.iocoder.yudao.module.trade.event.RoomSessionEvent;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * 预订随会话离店完成：会话结清关台或误开台取消（交易事务提交后），把该会话的"已到店"预订改为 COMPLETED，
 * 释放排他约束里原预订时段——否则提前离店后，同一包房在原预订时段内的新预订会被误拒。
 *
 * 事件不落库（见 {@link RoomSessionEvent}）：处理失败只记日志，预订保持 ARRIVED（时段被多占，不影响账务）。
 * 已知限制：被并入其他会话（并房）的会话不单独发事件，其预订在主会话关台时不会被完成。
 */
@Slf4j
@Component
public class ReservationSessionListener {

    @Resource
    private ReservationMapper svcReservationMapper;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onRoomSession(RoomSessionEvent e) {
        if (e.type() != RoomSessionEvent.Type.CLOSED && e.type() != RoomSessionEvent.Type.CANCELLED) {
            return;
        }
        String reason = e.type() == RoomSessionEvent.Type.CLOSED ? "结清离店，释放预订时段" : "误开台取消，释放预订时段";
        try {
            TenantUtils.execute(e.tenantId(), () -> StoreUtils.execute(e.storeId(),
                    () -> {
                        svcReservationMapper.completeBySession(e.sessionId(), e.atUtc(), reason);
                    }));
        } catch (RuntimeException ex) {
            log.warn("[service] 会话 {} 离店后完成预订失败：{}", e.sessionId(), ex.getMessage());
        }
    }

}
