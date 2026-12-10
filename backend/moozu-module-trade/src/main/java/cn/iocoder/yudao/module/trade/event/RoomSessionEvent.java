package cn.iocoder.yudao.module.trade.event;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 开台会话的包房占用变化（领域事件，Spring 应用事件）：开台、转房、结清关台、误开台取消。
 *
 * 在交易事务内发布；订阅方必须用 {@code @TransactionalEventListener(phase = AFTER_COMMIT)}，只在提交后处理，
 * 回滚的操作不会产生事件。事件不持久化：提交后、处理前进程崩溃会丢事件，订阅方要有对账兜底
 * （设备模块按"包房当前是否被占用"定期修正继电器期望状态）。需要跨进程 / 不丢的订阅方，改走发件箱表。
 *
 * @param type            事件类型
 * @param tenantId        租户
 * @param storeId         门店
 * @param sessionId       会话（关台时为主会话，含并入的会话）
 * @param occupiedRoomIds 本次开始占用的包房（开台、转入）
 * @param releasedRoomIds 本次释放的包房（转出、关台、取消）
 * @param atUtc           业务发生时间（UTC，交易时钟；离线重放时为网关记录的时间）
 */
public record RoomSessionEvent(Type type, Long tenantId, Long storeId, Long sessionId,
                               List<Long> occupiedRoomIds, List<Long> releasedRoomIds, LocalDateTime atUtc) {

    public enum Type {
        /** 开台 */
        OPENED,
        /** 转房（旧包房释放、新包房占用） */
        TRANSFERRED,
        /** 结清关台（含并入的会话） */
        CLOSED,
        /** 误开台取消 */
        CANCELLED
    }

}
