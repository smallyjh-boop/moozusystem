package cn.iocoder.yudao.module.app.job;

import cn.iocoder.yudao.framework.store.core.lock.MoozuJobLock;
import cn.iocoder.yudao.framework.store.core.util.StoreUtils;
import cn.iocoder.yudao.framework.tenant.core.service.TenantFrameworkService;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.module.app.service.CustomerReservationPayService;
import cn.iocoder.yudao.module.app.service.MiniPayService;
import cn.iocoder.yudao.module.app.service.ReservationNoticeService;
import cn.iocoder.yudao.module.roomsvc.service.OnlineReservationService;
import cn.iocoder.yudao.module.roomsvc.service.ReservationService;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import cn.iocoder.yudao.module.store.dal.mysql.StoreMapper;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * 预订自动化（I1）：不用店员盯着。每 moozu.app.reservation-scan-ms（默认 30 秒）逐店执行，多实例只有一个在跑（{@link MoozuJobLock}）：
 * <ol>
 *     <li>定金支付单收尾：补单（回调丢失）、过期 / 已取消的向通道关单（顾客已付则入账或退款）、退款重试</li>
 *     <li>释放：到期未付定金、超过保留时间未到店</li>
 *     <li>门店停用：取消快到店的线上预订并退定金</li>
 *     <li>自动退回已结束预订里没抵扣的线上定金</li>
 *     <li>到店前自动分房</li>
 *     <li>通知：预订成功 / 即将到店 / 取消</li>
 * </ol>
 * 每一步都是条件更新、可重复执行；某一步失败不影响其他步骤和其他门店。
 */
@Slf4j
@Component
public class ReservationAutoJob {

    @Resource
    private MoozuJobLock moozuJobLock;
    @Resource
    private TenantFrameworkService tenantFrameworkService;
    @Resource
    private StoreMapper appStoreMapper;
    @Resource
    private ReservationService appReservationService;
    @Resource
    private OnlineReservationService onlineReservationService;
    @Resource
    private CustomerReservationPayService customerReservationPayService;
    @Resource
    private ReservationNoticeService reservationNoticeService;

    @Value("${moozu.app.reservation-scan-enabled:true}")
    private boolean scanEnabled;

    @Scheduled(fixedDelayString = "${moozu.app.reservation-scan-ms:30000}",
            initialDelayString = "${moozu.app.reservation-scan-ms:30000}")
    public void scheduledScan() {
        if (scanEnabled) {
            moozuJobLock.tryRun("app:reservation-auto", Duration.ofMinutes(5), Duration.ZERO, this::scanAll);
        }
    }

    private void scanAll() {
        for (Long tenantId : tenantFrameworkService.getTenantIdList()) {
            try {
                TenantUtils.execute(tenantId, () -> {
                    for (StoreDO store : appStoreMapper.selectList()) {
                        StoreUtils.execute(store.getId(), () -> scanStore(store));
                    }
                });
            } catch (RuntimeException e) {
                log.warn("[app] 品牌 {} 预订自动处理失败：{}", tenantId, e.getMessage());
            }
        }
    }

    /** 处理一家门店（门店上下文） */
    public void scanStore(StoreDO store) {
        step(store, "定金支付单收尾", () -> customerReservationPayService.syncStore());
        step(store, "释放", () -> appReservationService.releaseOverdue());
        step(store, "门店停用取消", () -> onlineReservationService.cancelWhenStoreClosed());
        step(store, "退未抵扣定金", () -> appReservationService.refundLeftDeposits(MiniPayService.CHANNEL));
        step(store, "自动分房", () -> appReservationService.autoAssign());
        step(store, "通知", () -> reservationNoticeService.scan(store));
    }

    private static void step(StoreDO store, String name, Runnable task) {
        try {
            task.run();
        } catch (RuntimeException e) {
            log.warn("[app] 门店 {} 预订自动处理「{}」失败", store.getId(), name, e);
        }
    }

}
