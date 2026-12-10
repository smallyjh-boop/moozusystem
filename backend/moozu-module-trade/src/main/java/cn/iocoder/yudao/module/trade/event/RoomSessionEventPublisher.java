package cn.iocoder.yudao.module.trade.event;

import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import jakarta.annotation.Resource;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;

/** 在交易事务内发布 {@link RoomSessionEvent}（租户、门店取当前上下文） */
@Component
public class RoomSessionEventPublisher {

    @Resource
    private ApplicationEventPublisher publisher;

    public void publish(RoomSessionEvent.Type type, Long sessionId, List<Long> occupied, List<Long> released,
                        LocalDateTime atUtc) {
        publisher.publishEvent(new RoomSessionEvent(type, TenantContextHolder.getRequiredTenantId(),
                StoreContextHolder.getRequiredStoreId(), sessionId, List.copyOf(occupied), List.copyOf(released), atUtc));
    }

}
