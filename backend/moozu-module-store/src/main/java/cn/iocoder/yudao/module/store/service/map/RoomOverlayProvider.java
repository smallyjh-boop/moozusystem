package cn.iocoder.yudao.module.store.service.map;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * 房态叠加标记的提供方（SPI）：呼叫服务、预订将至等由各业务模块实现并注册为 Bean，门店模块不依赖它们。
 * 必须在门店上下文中调用，只返回当前门店的数据；实现只读（可做惰性的状态收敛），失败时由房态聚合忽略。
 *
 * 叠加标记含 {@link RoomStatusService#OVERLAY_RESERVATION_SOON} 且包房空闲时，基础状态显示为"预订"。
 */
public interface RoomOverlayProvider {

    /**
     * @param now 业务当前时间（交易时钟）
     * @return 包房编号 → 叠加标记（如 CALL、CALL_TIMEOUT、RESERVATION_SOON）
     */
    Map<Long, List<String>> roomOverlays(Instant now);

}
