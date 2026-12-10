package cn.iocoder.yudao.module.marketing.controller.admin;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.module.marketing.controller.admin.vo.MktCouponPageItemVO;
import cn.iocoder.yudao.module.marketing.controller.admin.vo.MktCouponPageReqVO;
import cn.iocoder.yudao.framework.store.core.aop.StoreRequired;
import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.marketing.channel.MockTouchChannel;
import cn.iocoder.yudao.module.marketing.dal.dataobject.*;
import cn.iocoder.yudao.module.marketing.job.MarketingDailyJob;
import cn.iocoder.yudao.module.marketing.service.*;
import cn.iocoder.yudao.module.platform.api.entitlement.FeatureKeys;
import cn.iocoder.yudao.module.platform.api.entitlement.FundOperation;
import cn.iocoder.yudao.module.platform.api.entitlement.RequireFeature;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import lombok.Data;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.List;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;

/**
 * 营销自动化（品牌级，套餐功能键 marketing）：优惠券模板与发券 / 领取、人群圈选、活动（发券、生日、沉睡、充值送）与执行、
 * 触达记录、退订、效果统计、模拟通道发件箱、手动触发每日任务。
 */
@Tag(name = "管理后台 - 营销自动化")
@RestController
@RequestMapping("/marketing")
@Validated
@RequireFeature(FeatureKeys.MARKETING)
public class MarketingController {

    @Resource
    private MktCouponService mktCouponService;
    @Resource
    private MktSegmentService mktSegmentService;
    @Resource
    private MktCampaignService mktCampaignService;
    @Resource
    private MktTouchService mktTouchService;
    @Resource
    private MarketingTime marketingTime;
    @Resource
    private MarketingDailyJob marketingDailyJob;
    @Resource
    private ObjectProvider<MockTouchChannel> mockTouchChannelProvider;

    @Data
    public static class IssueReq {
        @NotNull private Long templateId;
        @NotNull private Long memberId;
        @NotBlank @Size(max = 64) private String idempotencyKey;
    }

    @Data
    public static class SegmentSaveReq {
        private Long id;
        @NotBlank @Size(max = 64) private String name;
        private MktSegmentService.Conditions conditions;
    }

    @Data
    public static class StatusReq {
        @NotNull private Long id;
        /** activate / pause / end */
        @NotBlank private String action;
    }

    @Data
    public static class IdReq {
        @NotNull private Long id;
    }

    @Data
    public static class UnsubscribeReq {
        @NotNull private Long memberId;
        /** SMS / WECOM / MINI_APP / ALL */
        @NotBlank private String channel;
        @Size(max = 200) private String reason;
    }

    @Data
    public static class RechargeReq {
        @NotNull private Long memberId;
        @NotNull @Min(1) private Long principal;
        @NotBlank @Size(max = 64) private String idempotencyKey;
    }

    // ==================== 优惠券 ====================

    @PostMapping("/coupon-template/save")
    @Operation(summary = "新建 / 修改券模板（按编码）")
    @PreAuthorize("@ss.hasPermission('marketing:coupon:update')")
    public CommonResult<MktCouponTemplateDO> saveTemplate(@RequestBody MktCouponService.TemplateSave req) {
        return success(mktCouponService.saveTemplate(req));
    }

    @GetMapping("/coupon-template/list")
    @Operation(summary = "券模板列表（含已发数量）")
    @PreAuthorize("@ss.hasPermission('marketing:coupon:query')")
    public CommonResult<List<MktCouponTemplateDO>> listTemplates() {
        return success(mktCouponService.listTemplates());
    }

    @PostMapping("/coupon/issue")
    @Operation(summary = "手工发券（配额、每人限领，幂等）")
    @PreAuthorize("@ss.hasPermission('marketing:coupon:issue')")
    public CommonResult<MktCouponDO> issue(@Valid @RequestBody IssueReq req) {
        return success(mktCouponService.issue(req.getTemplateId(), req.getMemberId(), MktCouponService.SOURCE_MANUAL, null,
                "manual:" + req.getIdempotencyKey(), marketingTime.nowUtc()));
    }

    @PostMapping("/coupon/claim")
    @Operation(summary = "会员领券（模板须允许领取；前台代领 / 小程序领取，幂等）")
    @PreAuthorize("@ss.hasPermission('marketing:coupon:issue')")
    public CommonResult<MktCouponDO> claim(@Valid @RequestBody IssueReq req) {
        return success(mktCouponService.claim(req.getTemplateId(), req.getMemberId(), req.getIdempotencyKey(),
                marketingTime.nowUtc()));
    }

    @PostMapping("/coupon/revoke")
    @Operation(summary = "作废未使用的券")
    @PreAuthorize("@ss.hasPermission('marketing:coupon:issue')")
    public CommonResult<Boolean> revokeCoupon(@Valid @RequestBody IdReq req) {
        mktCouponService.revoke(req.getId());
        return success(true);
    }

    @GetMapping("/coupon/page")
    @Operation(summary = "券记录分页（全品牌）：按模板 / 状态 / 会员 / 来源 / 活动 / 核销门店 / 券码筛选，附模板名称与会员昵称")
    @PreAuthorize("@ss.hasPermission('marketing:coupon:query')")
    public CommonResult<PageResult<MktCouponPageItemVO>> pageCoupons(@Valid MktCouponPageReqVO req) {
        return success(mktCouponService.page(req, marketingTime.nowUtc()));
    }

    @GetMapping("/coupon/list")
    @Operation(summary = "会员的券")
    @PreAuthorize("@ss.hasPermission('marketing:coupon:query')")
    public CommonResult<List<MktCouponDO>> listCoupons(@RequestParam("memberId") Long memberId) {
        return success(mktCouponService.listByMember(memberId));
    }

    // ==================== 人群 ====================

    @PostMapping("/segment/save")
    @Operation(summary = "新建 / 修改人群")
    @PreAuthorize("@ss.hasPermission('marketing:segment:update')")
    public CommonResult<MktSegmentDO> saveSegment(@Valid @RequestBody SegmentSaveReq req) {
        return success(mktSegmentService.save(req.getId(), req.getName(), req.getConditions()));
    }

    @GetMapping("/segment/list")
    @Operation(summary = "人群列表")
    @PreAuthorize("@ss.hasPermission('marketing:segment:query')")
    public CommonResult<List<MktSegmentDO>> listSegments() {
        return success(mktSegmentService.list());
    }

    @PostMapping("/segment/preview")
    @Operation(summary = "圈选预览：人数 + 前 20 人（手机号脱敏）")
    @PreAuthorize("@ss.hasPermission('marketing:segment:query')")
    public CommonResult<MktSegmentService.Preview> preview(@RequestBody MktSegmentService.Conditions conditions) {
        return success(mktSegmentService.preview(conditions, marketingTime.brandToday()));
    }

    // ==================== 活动 ====================

    @PostMapping("/campaign/save")
    @Operation(summary = "新建 / 修改活动（草稿或暂停时可改）")
    @PreAuthorize("@ss.hasPermission('marketing:campaign:update')")
    public CommonResult<MktCampaignDO> saveCampaign(@RequestBody MktCampaignService.CampaignSave req) {
        return success(mktCampaignService.save(req));
    }

    @PostMapping("/campaign/status")
    @Operation(summary = "启用 / 暂停 / 结束活动")
    @PreAuthorize("@ss.hasPermission('marketing:campaign:update')")
    public CommonResult<MktCampaignDO> changeStatus(@Valid @RequestBody StatusReq req) {
        return success(mktCampaignService.changeStatus(req.getId(), req.getAction()));
    }

    @GetMapping("/campaign/list")
    @Operation(summary = "活动列表")
    @PreAuthorize("@ss.hasPermission('marketing:campaign:query')")
    public CommonResult<List<MktCampaignDO>> listCampaigns() {
        return success(mktCampaignService.list());
    }

    @PostMapping("/campaign/execute")
    @Operation(summary = "立即执行活动（批次幂等：ONCE 只执行一次，DAILY 每营业日一次；中断后重跑补齐）")
    @PreAuthorize("@ss.hasPermission('marketing:campaign:run')")
    public CommonResult<MktCampaignRunDO> execute(@Valid @RequestBody IdReq req) {
        return success(mktCampaignService.execute(req.getId(), marketingTime.brandToday(), marketingTime.nowUtc()));
    }

    @GetMapping("/campaign/stats")
    @Operation(summary = "效果统计：发送、跳过（频控 / 退订 / 无联系方式）、失败、发券、核销、到店、带来消费、充值")
    @PreAuthorize("@ss.hasPermission('marketing:stats:query')")
    public CommonResult<MktCampaignService.Stats> stats(@RequestParam("id") Long id) {
        return success(mktCampaignService.stats(id));
    }

    @GetMapping("/touch/list")
    @Operation(summary = "触达记录（按活动或会员；收件人脱敏）")
    @PreAuthorize("@ss.hasPermission('marketing:touch:query')")
    public CommonResult<List<MktTouchDO>> touches(@RequestParam(value = "campaignId", required = false) Long campaignId,
                                                  @RequestParam(value = "memberId", required = false) Long memberId) {
        if (campaignId != null) {
            return success(mktTouchService.listByCampaign(campaignId));
        }
        return success(memberId == null ? List.of() : mktTouchService.listByMember(memberId));
    }

    @PostMapping("/job/run")
    @Operation(summary = "手动执行当前品牌的每日任务（过期处理 + 到期活动），与定时任务 marketingDailyJob 相同")
    @PreAuthorize("@ss.hasPermission('marketing:campaign:run')")
    public CommonResult<MarketingDailyJob.Result> runJob() {
        return success(marketingDailyJob.runForCurrentTenant());
    }

    // ==================== 退订 ====================

    @PostMapping("/unsubscribe")
    @Operation(summary = "退订（某通道或 ALL，幂等）")
    @PreAuthorize("@ss.hasPermission('marketing:unsubscribe:update')")
    public CommonResult<Boolean> unsubscribe(@Valid @RequestBody UnsubscribeReq req) {
        mktTouchService.unsubscribe(req.getMemberId(), req.getChannel(), req.getReason(), marketingTime.nowUtc());
        return success(true);
    }

    @PostMapping("/resubscribe")
    @Operation(summary = "恢复订阅")
    @PreAuthorize("@ss.hasPermission('marketing:unsubscribe:update')")
    public CommonResult<Boolean> resubscribe(@Valid @RequestBody UnsubscribeReq req) {
        mktTouchService.resubscribe(req.getMemberId(), req.getChannel());
        return success(true);
    }

    @GetMapping("/unsubscribe/list")
    @Operation(summary = "会员的退订记录")
    @PreAuthorize("@ss.hasPermission('marketing:touch:query')")
    public CommonResult<List<MktUnsubscribeDO>> listUnsubscribes(@RequestParam("memberId") Long memberId) {
        return success(mktTouchService.listUnsubscribes(memberId));
    }

    // ==================== 充值送 ====================

    @PostMapping("/recharge")
    @StoreRequired
    @FundOperation
    @Operation(summary = "储值充值（命中充值送活动时按档位送赠送金 / 券，同一事务，幂等）")
    @PreAuthorize("@ss.hasPermission('marketing:recharge:create')")
    public CommonResult<MktCampaignService.RechargeResult> recharge(@Valid @RequestBody RechargeReq req) {
        return success(mktCampaignService.recharge(req.getMemberId(), req.getPrincipal(), req.getIdempotencyKey(),
                StoreContextHolder.getRequiredStoreId(), marketingTime.nowUtc()));
    }

    // ==================== 模拟通道 ====================

    @GetMapping("/mock-channel/messages")
    @Operation(summary = "模拟通道最近发送的消息（当前品牌，最多 200 条；仅模拟通道开启时有数据）")
    @PreAuthorize("@ss.hasPermission('marketing:touch:query')")
    public CommonResult<List<MockTouchChannel.Sent>> mockMessages() {
        MockTouchChannel mock = mockTouchChannelProvider.getIfAvailable();
        return success(mock == null ? List.of() : mock.recent(TenantContextHolder.getRequiredTenantId(), 200));
    }

}
