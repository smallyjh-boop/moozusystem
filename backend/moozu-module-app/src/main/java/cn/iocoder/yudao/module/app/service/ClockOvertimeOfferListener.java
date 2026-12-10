package cn.iocoder.yudao.module.app.service;

import cn.iocoder.yudao.framework.store.core.util.StoreUtils;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.module.clock.service.ClockOvertimeOfferedEvent;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * 超时转加钟（E4）：钟房发起邀请后，生成加钟确认码（与技师发起加钟相同的 CLOCK_EXT 小程序码），
 * 并给本会话授权过订阅的顾客发"加钟待确认"订阅消息（第 4 栏"服务已超时，是否加钟？"）。失败只记日志，顾客仍可在包房页确认。
 */
@Slf4j
@Component
public class ClockOvertimeOfferListener {

    public static final String NOTE = "服务已超时，是否加钟？";

    @Resource
    private MiniSceneService miniSceneService;

    @EventListener
    public void onOffered(ClockOvertimeOfferedEvent event) {
        try {
            TenantUtils.execute(event.tenantId(), () -> StoreUtils.execute(event.storeId(),
                    () -> miniSceneService.createClockExtensionScene(event.token(), NOTE)));
        } catch (RuntimeException e) {
            log.warn("[app] 超时转加钟邀请 {} 生成确认码 / 推送失败：{}", event.extensionId(), e.getMessage());
        }
    }

}
