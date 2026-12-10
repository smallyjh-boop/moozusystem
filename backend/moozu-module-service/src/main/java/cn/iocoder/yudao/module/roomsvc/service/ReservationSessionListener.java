package cn.iocoder.yudao.module.roomsvc.service;

import cn.iocoder.yudao.framework.store.core.util.StoreUtils;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.module.roomsvc.dal.mysql.ReservationMapper;
import cn.iocoder.yudao.module.trade.api.RoomSessionQueryApi;
import cn.iocoder.yudao.module.trade.event.RoomSessionEvent;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * 预订随会话离店完成：会话结清关台或误开台取消（交易事务提交后），把该会话的"已到店"预订改为 COMPLETED，
 * 释放排他约束里原预订时段——否则提前离店后，同一包房在原预订时段内的新预订会被误拒。
 *
 * 事件不落库（见 {@link RoomSessionEvent}）：处理失败只记日志，预订保持 ARRIVED（时段被多占，不影响账务）。
 * 并房：被并入（MERGED）的会话不单独发事件，主会话结清 / 取消时按 merged_into_session_id 经交易只读接口
 * {@link RoomSessionQueryApi} 查出并入会话，它们的"已到店"预订一并完成。
 */
@Slf4j
@Component
public class ReservationSessionListener {

    @Resource
    private ReservationMapper svcReservationMapper;
    @Resource
    private ObjectProvider<RoomSessionQueryApi> svcRoomSessionQueryApi;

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
                        RoomSessionQueryApi queryApi = svcRoomSessionQueryApi.getIfAvailable();
                        if (queryApi != null) {
                            for (Long merged : queryApi.listMergedSessionIds(e.sessionId())) {
                                svcReservationMapper.completeBySession(merged, e.atUtc(), reason + "（并房）");
                            }
                        }
                    }));
        } catch (RuntimeException ex) {
            log.warn("[service] 会话 {} 离店后完成预订失败：{}", e.sessionId(), ex.getMessage());
        }
    }

}
