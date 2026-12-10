package cn.iocoder.yudao.module.platform.job;

import cn.iocoder.yudao.framework.quartz.core.handler.JobHandler;
import cn.iocoder.yudao.module.platform.service.billing.PlatformBillingService;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 平台订阅计费定时任务（建议每小时一次）：快照用量、按周期出账、推进订阅状态（到期 → 宽限 → 只读）。
 * 在"基础设施 → 定时任务"里新建，处理器名 platformBillingJob。幂等：同一周期只出一张账单。
 */
@Slf4j
@Component("platformBillingJob")
public class PlatformBillingJob implements JobHandler {

    @Resource
    private PlatformBillingService billingService;

    @Override
    public String execute(String param) {
        PlatformBillingService.CycleResult r = billingService.runCycle();
        log.info("[execute][订阅计费：订阅 {} 个，出账 {} 张，状态变化 {} 个，失败 {} 个]",
                r.subscriptions(), r.billsGenerated(), r.statusChanged(), r.errors().size());
        return String.format("订阅 %d 个，出账 %d 张，状态变化 %d 个，失败 %s", r.subscriptions(), r.billsGenerated(),
                r.statusChanged(), r.errors());
    }

}
