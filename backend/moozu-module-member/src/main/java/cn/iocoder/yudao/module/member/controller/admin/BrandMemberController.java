package cn.iocoder.yudao.module.member.controller.admin;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.common.pojo.PageResult;
import cn.iocoder.yudao.framework.common.util.servlet.ServletUtils;
import cn.iocoder.yudao.framework.store.core.aop.StoreRequired;
import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.module.member.controller.admin.vo.*;
import cn.iocoder.yudao.module.member.dal.dataobject.BrandMemberDO;
import cn.iocoder.yudao.module.member.dal.dataobject.BrandMemberLevelDO;
import cn.iocoder.yudao.module.member.dal.dataobject.BrandMemberPiiAuditDO;
import cn.iocoder.yudao.module.member.service.BrandMemberLevelService;
import cn.iocoder.yudao.module.member.service.BrandMemberService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;

/**
 * 会员档案接口（品牌级）。开卡需带 store-id（记开卡门店）；其余接口按品牌（租户）隔离，不需要门店。
 * 手机号默认只返回脱敏值；明文需 member:mobile:view，且每次查看都写审计。
 */
@Tag(name = "管理后台 - 会员档案")
@RestController
@RequestMapping("/member")
@Validated
public class BrandMemberController {

    @Resource
    private BrandMemberService memberService;
    @Resource
    private BrandMemberLevelService levelService;

    @Data
    public static class TagsReq {
        @NotNull private Long memberId;
        private List<String> add;
        private List<String> remove;
    }

    @Data
    public static class ViewMobileReq {
        @NotNull private Long id;
        @NotBlank @Size(max = 250) private String reason;
    }

    @Data
    public static class LevelSaveReq {
        @NotBlank @Size(max = 32) private String levelCode;
        @NotBlank @Size(max = 64) private String name;
        @NotNull private Integer levelRank;
        @NotNull private Long thresholdSpend;
        @NotBlank private String currency;
        @NotNull private Integer discountBps;
        private Integer status;
    }

    @PostMapping("/open")
    @StoreRequired
    @Operation(summary = "前台开卡：按手机号查找或创建全局账号，在当前品牌建档（已有则返回已有档案），开卡门店为当前门店")
    @PreAuthorize("@ss.hasPermission('member:member:create')")
    public CommonResult<BrandMemberService.OpenResult> open(@Valid @RequestBody MemberOpenReqVO req) {
        return success(memberService.open(req, StoreContextHolder.getRequiredStoreId()));
    }

    @GetMapping("/find-by-mobile")
    @Operation(summary = "前台按手机号查找本品牌会员（盲索引精确匹配，返回脱敏信息；本品牌没有则返回空）")
    @PreAuthorize("@ss.hasPermission('member:member:query')")
    public CommonResult<MemberRespVO> findByMobile(@RequestParam(value = "countryCallingCode", defaultValue = "86") String cc,
                                                   @RequestParam("mobile") String mobile) {
        BrandMemberDO member = memberService.findByMobile(cc, mobile);
        return success(member == null ? null : memberService.detail(member.getId()));
    }

    @GetMapping("/page")
    @Operation(summary = "会员列表（分页；手机号精确查、按标签 / 等级 / 状态筛；手机号脱敏）")
    @PreAuthorize("@ss.hasPermission('member:member:query')")
    public CommonResult<PageResult<MemberRespVO>> page(@Valid MemberPageReqVO req) {
        return success(memberService.page(req));
    }

    @GetMapping("/get")
    @Operation(summary = "会员详情（脱敏，含分店到店统计）")
    @PreAuthorize("@ss.hasPermission('member:member:query')")
    public CommonResult<MemberRespVO> get(@RequestParam("id") Long id) {
        return success(memberService.detail(id));
    }

    @PostMapping("/mobile/view")
    @Operation(summary = "查看手机号明文（需 member:mobile:view，必须填原因，写审计）")
    @PreAuthorize("@ss.hasPermission('member:mobile:view')")
    public CommonResult<Map<String, String>> viewMobile(@Valid @RequestBody ViewMobileReq req) {
        // 明文为规范化格式"区号-号码"
        String normalized = memberService.viewMobile(req.getId(), req.getReason(), getLoginUserId(),
                ServletUtils.getClientIP(), Instant.now());
        int dash = normalized.indexOf('-');
        return success(Map.of("countryCallingCode", normalized.substring(0, dash),
                "mobile", normalized.substring(dash + 1)));
    }

    @GetMapping("/mobile-audit/list")
    @Operation(summary = "手机号明文查看审计（最近 200 条，可按会员筛）")
    @PreAuthorize("@ss.hasPermission('member:mobile:audit')")
    public CommonResult<List<BrandMemberPiiAuditDO>> audits(@RequestParam(value = "memberId", required = false) Long memberId) {
        return success(memberService.listAudits(memberId));
    }

    @PostMapping("/update")
    @Operation(summary = "改资料（昵称、性别、生日、等级、状态）")
    @PreAuthorize("@ss.hasPermission('member:member:update')")
    public CommonResult<MemberRespVO> update(@Valid @RequestBody MemberUpdateReqVO req) {
        return success(memberService.update(req));
    }

    @PostMapping("/tags")
    @Operation(summary = "打标签 / 去标签（幂等），返回当前标签")
    @PreAuthorize("@ss.hasPermission('member:member:update')")
    public CommonResult<List<String>> tags(@Valid @RequestBody TagsReq req) {
        return success(memberService.updateTags(req.getMemberId(), req.getAdd(), req.getRemove()));
    }

    @GetMapping("/tag/list")
    @Operation(summary = "品牌内已用标签及人数")
    @PreAuthorize("@ss.hasPermission('member:member:query')")
    public CommonResult<Map<String, Long>> tagList() {
        return success(memberService.tagCounts());
    }

    @GetMapping("/level/list")
    @Operation(summary = "会员等级表")
    @PreAuthorize("@ss.hasPermission('member:level:query')")
    public CommonResult<List<BrandMemberLevelDO>> levels() {
        return success(levelService.list());
    }

    @PostMapping("/level/save")
    @Operation(summary = "新增 / 修改等级（按编码）")
    @PreAuthorize("@ss.hasPermission('member:level:update')")
    public CommonResult<BrandMemberLevelDO> saveLevel(@Valid @RequestBody LevelSaveReq req) {
        BrandMemberLevelService.SaveReq save = new BrandMemberLevelService.SaveReq();
        save.setLevelCode(req.getLevelCode());
        save.setName(req.getName());
        save.setLevelRank(req.getLevelRank());
        save.setThresholdSpend(req.getThresholdSpend());
        save.setCurrency(req.getCurrency());
        save.setDiscountBps(req.getDiscountBps());
        save.setStatus(req.getStatus());
        return success(levelService.save(save));
    }

    @GetMapping("/level/discount-expression")
    @Operation(summary = "按等级表生成计价规则的 discountBps 表达式（发布房费规则时使用）")
    @PreAuthorize("@ss.hasPermission('member:level:query')")
    public CommonResult<String> discountExpression() {
        return success(levelService.discountExpression());
    }

}
