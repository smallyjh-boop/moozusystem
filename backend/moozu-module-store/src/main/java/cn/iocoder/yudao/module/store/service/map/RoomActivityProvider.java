package cn.iocoder.yudao.module.store.service.map;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 包房实时占用信息的提供方（SPI）。门店模块不依赖交易模块，由交易模块（moozu-module-trade）实现并注册为 Bean；
 * 没有实现时房态聚合把所有包房当作空闲。以后钟房、预订、设备模块可以各自再提供叠加标记（TODO）。
 *
 * 必须在门店上下文中调用，只返回当前门店的数据。
 */
public interface RoomActivityProvider {

    /** 当前门店所有被占用的包房（每间包房一条） */
    List<RoomActivity> activeRooms();

    /** 业务当前时间（交易时钟，本地调试可前拨） */
    Instant now();

    /**
     * @param roomId          包房
     * @param sessionId       结账会话（并房时为并入的目标会话）
     * @param occupyingSessionId 实际占用这间包房的会话（并房后与 sessionId 不同）
     * @param sessionStatus   OPEN 消费中 / SETTLING 结账中
     * @param billId          结账会话的账单
     * @param guestCount      人数
     * @param openedAtUtc     结账会话开台时间（UTC）
     * @param settleStartedAtUtc 开始结账时间（UTC），未结账为空
     * @param estimatedDue    应收预估（最小货币单位）：结账中为冻结的应收；消费中为已点明细 + 按当前时刻试算的房费；试算失败为空
     * @param paidAmount      已收
     * @param currency        币种
     */
    record RoomActivity(Long roomId, Long sessionId, Long occupyingSessionId, String sessionStatus, Long billId,
                        Integer guestCount, LocalDateTime openedAtUtc, LocalDateTime settleStartedAtUtc,
                        Long estimatedDue, Long paidAmount, String currency) {
    }

}
