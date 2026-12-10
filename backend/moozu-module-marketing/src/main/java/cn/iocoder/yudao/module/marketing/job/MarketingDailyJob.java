package cn.iocoder.yudao.module.marketing.job;

import cn.iocoder.yudao.framework.quartz.core.handler.JobHandler;
import cn.iocoder.yudao.framework.tenant.core.job.TenantJob;
import cn.iocoder.yudao.module.marketing.service.MarketingTime;
import cn.iocoder.yudao.module.marketing.service.MktCampaignService;
import cn.iocoder.yudao.module.marketing.service.MktCouponService;
import cn.iocoder.yudao.module.member.service.BrandMemberCardService;
import cn.iocoder.yudao.module.member.service.BrandMemberPointsService;
import jakarta.annotation.Resource;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 营销 / 会员权益每日任务（建议每小时一次，幂等）：券过期、积分过期、次卡过期、执行到期的活动
 * （生日关怀、沉睡唤醒、每日发券；每个营业日一个批次，已完成的跳过）。
 * 在"基础设施 → 定时任务"里新建，处理器名 marketingDailyJob；@TenantJob 逐个品牌执行。
 * 手动触发当前品牌：POST /admin-api/marketing/job/run。
 */
@Slf4j
@Component("marketingDailyJob")
public class MarketingDailyJob implements JobHandler {

    @Resource
    private MarketingTime marketingTime;
    @Resource
    private MktCouponService mktCouponService;
    @Resource
    private MktCampaignService mktCampaignService;
    @Resource
    private BrandMemberCardService brandMemberCardService;
    @Resource
    private BrandMemberPointsService brandMemberPointsService;

    @Data
    public static class Result {
        private LocalDate brandToday;
        private int couponsExpired;
        private long pointsExpired;
        private int cardsExpired;
        private int campaignRuns;
    }

    @Override
    @TenantJob
    public String execute(String param) {
        Result r = runForCurrentTenant();
        log.info("[execute][营销日任务：{}]", r);
        return r.toString();
    }

    /** 当前品牌执行一次 */
    public Result runForCurrentTenant() {
        LocalDateTime nowUtc = marketingTime.nowUtc();
        LocalDate today = marketingTime.brandToday();
        Result r = new Result();
        r.setBrandToday(today);
        r.setCouponsExpired(mktCouponService.expireDue(nowUtc));
        r.setPointsExpired(brandMemberPointsService.expireDue(today, nowUtc));
        r.setCardsExpired(brandMemberCardService.expireDue(nowUtc));
        r.setCampaignRuns(mktCampaignService.runDue(today, nowUtc).size());
        return r;
    }

}
