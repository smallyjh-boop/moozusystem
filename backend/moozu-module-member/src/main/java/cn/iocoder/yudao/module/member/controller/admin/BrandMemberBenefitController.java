package cn.iocoder.yudao.module.member.controller.admin;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.store.core.aop.StoreRequired;
import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.module.member.dal.dataobject.*;
import cn.iocoder.yudao.module.member.service.BrandMemberCardService;
import cn.iocoder.yudao.module.member.service.BrandMemberPointsService;
import cn.iocoder.yudao.module.member.service.imports.BrandMemberImportService;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreDO;
import cn.iocoder.yudao.module.store.dal.mysql.StoreMapper;
import cn.iocoder.yudao.module.store.service.store.BusinessDayUtils;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import lombok.Data;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Comparator;
import java.util.List;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;
import static cn.iocoder.yudao.module.member.enums.MemberBenefitErrorCodes.IMPORT_FILE_INVALID;

/**
 * 会员补全（品牌级）：次卡卡种、持卡查询、积分查询与调整、老系统导入。
 * 售卡、退卡、结账核销、积分抵现 / 兑换涉及收款与账单，在营销模块的 /member/benefit/* 接口。
 */
@Tag(name = "管理后台 - 会员次卡 / 积分 / 导入")
@RestController
@RequestMapping("/member")
@Validated
public class BrandMemberBenefitController {

    @Resource
    private BrandMemberCardService brandMemberCardService;
    @Resource
    private BrandMemberPointsService brandMemberPointsService;
    @Resource
    private BrandMemberImportService brandMemberImportService;
    @Resource
    private StoreMapper storeMapper;

    @Data
    public static class AdjustReq {
        @NotNull private Long memberId;
        @NotNull private Long delta;
        @NotBlank @Size(max = 250) private String reason;
        @NotBlank @Size(max = 64) private String idempotencyKey;
    }

    @Data
    public static class PrecheckReq {
        @Size(max = 200) private String fileName;
        /** CSV 文本（UTF-8） */
        @NotBlank private String csvText;
    }

    @Data
    public static class BatchReq {
        @NotNull private Long batchId;
        /** 本次最多处理的行数（断点续传：分多次调用） */
        @Min(1) @Max(2000) private Integer maxRows;
    }

    // ==================== 次卡 ====================

    @PostMapping("/card-type/save")
    @Operation(summary = "新建 / 修改卡种（按编码；已售出的卡按购卡时快照，不受影响）")
    @PreAuthorize("@ss.hasPermission('member:card-type:update')")
    public CommonResult<BrandMemberCardTypeDO> saveCardType(@RequestBody BrandMemberCardService.CardTypeSave req) {
        return success(brandMemberCardService.saveType(req));
    }

    @GetMapping("/card-type/list")
    @Operation(summary = "卡种列表")
    @PreAuthorize("@ss.hasPermission('member:card-type:query')")
    public CommonResult<List<BrandMemberCardTypeDO>> listCardTypes() {
        return success(brandMemberCardService.listTypes());
    }

    @GetMapping("/card/list")
    @Operation(summary = "会员持有的卡（含各次数池剩余、建议退款）")
    @PreAuthorize("@ss.hasPermission('member:card:query')")
    public CommonResult<List<BrandMemberCardService.CardDetail>> listCards(@RequestParam("memberId") Long memberId) {
        return success(brandMemberCardService.listByMember(memberId));
    }

    @GetMapping("/card/get")
    @Operation(summary = "卡详情")
    @PreAuthorize("@ss.hasPermission('member:card:query')")
    public CommonResult<BrandMemberCardService.CardDetail> getCard(@RequestParam("id") Long id) {
        return success(brandMemberCardService.detail(id));
    }

    @GetMapping("/card/ledger")
    @Operation(summary = "卡次数流水（只追加）")
    @PreAuthorize("@ss.hasPermission('member:card:query')")
    public CommonResult<List<BrandMemberCardLedgerDO>> cardLedger(@RequestParam("cardId") Long cardId) {
        return success(brandMemberCardService.ledger(cardId));
    }

    // ==================== 积分 ====================

    @GetMapping("/points/summary")
    @Operation(summary = "积分账户：余额、未过期可用、累计、最近到期")
    @PreAuthorize("@ss.hasPermission('member:points:query')")
    public CommonResult<BrandMemberPointsService.Summary> pointsSummary(@RequestParam("memberId") Long memberId) {
        return success(brandMemberPointsService.summary(memberId, brandToday()));
    }

    @GetMapping("/points/ledger")
    @Operation(summary = "积分流水（最近 500 条）")
    @PreAuthorize("@ss.hasPermission('member:points:query')")
    public CommonResult<List<BrandMemberPointsLedgerDO>> pointsLedger(@RequestParam("memberId") Long memberId) {
        return success(brandMemberPointsService.ledger(memberId));
    }

    @PostMapping("/points/adjust")
    @Operation(summary = "手工调整积分（正数补发、负数扣减，必须填原因，幂等）")
    @PreAuthorize("@ss.hasPermission('member:points:update')")
    public CommonResult<BrandMemberPointsLedgerDO> adjustPoints(@Valid @RequestBody AdjustReq req) {
        return success(brandMemberPointsService.adjust(req.getMemberId(), req.getDelta(), req.getReason(),
                "adjust:" + req.getIdempotencyKey(), brandToday(), BusinessDayUtils.utc(Instant.now())));
    }

    // ==================== 导入 ====================

    @PostMapping("/import/precheck")
    @StoreRequired
    @Operation(summary = "导入预检（CSV 文本）：格式错误、文件内重复、本品牌已存在；不写会员数据。目标门店为当前门店")
    @PreAuthorize("@ss.hasPermission('member:import:execute')")
    public CommonResult<BrandMemberImportService.Report> precheck(@Valid @RequestBody PrecheckReq req) {
        return success(doPrecheck(req.getFileName(), req.getCsvText().getBytes(StandardCharsets.UTF_8)));
    }

    @PostMapping(value = "/import/precheck-file", consumes = "multipart/form-data")
    @StoreRequired
    @Operation(summary = "导入预检（上传 CSV 文件，UTF-8）")
    @PreAuthorize("@ss.hasPermission('member:import:execute')")
    public CommonResult<BrandMemberImportService.Report> precheckFile(@RequestParam("file") MultipartFile file) {
        try {
            return success(doPrecheck(file.getOriginalFilename(), file.getBytes()));
        } catch (IOException e) {
            throw exception(IMPORT_FILE_INVALID, "读取上传文件失败");
        }
    }

    @PostMapping("/import/confirm")
    @Operation(summary = "确认导入（预检批次 → 导入中）")
    @PreAuthorize("@ss.hasPermission('member:import:execute')")
    public CommonResult<BrandMemberImportBatchDO> confirm(@Valid @RequestBody BatchReq req) {
        return success(brandMemberImportService.confirm(req.getBatchId(), getLoginUserId(), BusinessDayUtils.utc(Instant.now())));
    }

    @PostMapping("/import/run")
    @StoreRequired
    @Operation(summary = "执行导入（断点续传：每次最多 maxRows 行，默认 500；须在批次目标门店下调用）")
    @PreAuthorize("@ss.hasPermission('member:import:execute')")
    public CommonResult<BrandMemberImportBatchDO> run(@Valid @RequestBody BatchReq req) {
        return success(brandMemberImportService.run(req.getBatchId(), req.getMaxRows() == null ? 500 : req.getMaxRows(),
                StoreContextHolder.getRequiredStoreId(), BusinessDayUtils.utc(Instant.now())));
    }

    @PostMapping("/import/retry-failed")
    @Operation(summary = "失败行重置为待导入，之后再调用 run")
    @PreAuthorize("@ss.hasPermission('member:import:execute')")
    public CommonResult<BrandMemberImportBatchDO> retryFailed(@Valid @RequestBody BatchReq req) {
        return success(brandMemberImportService.retryFailed(req.getBatchId()));
    }

    @PostMapping("/import/cancel")
    @Operation(summary = "作废预检批次（确认前），清除手机号密文")
    @PreAuthorize("@ss.hasPermission('member:import:execute')")
    public CommonResult<BrandMemberImportBatchDO> cancel(@Valid @RequestBody BatchReq req) {
        return success(brandMemberImportService.cancel(req.getBatchId()));
    }

    @GetMapping("/import/get")
    @Operation(summary = "批次报告（计数 + 未通过的行，手机号脱敏）")
    @PreAuthorize("@ss.hasPermission('member:import:query')")
    public CommonResult<BrandMemberImportService.Report> report(@RequestParam("batchId") Long batchId) {
        return success(brandMemberImportService.report(batchId));
    }

    @GetMapping("/import/rows")
    @Operation(summary = "批次行明细（可按状态筛，最多 500 行，手机号脱敏）")
    @PreAuthorize("@ss.hasPermission('member:import:query')")
    public CommonResult<List<BrandMemberImportRowDO>> rows(@RequestParam("batchId") Long batchId,
                                                          @RequestParam(value = "status", required = false) String status) {
        return success(brandMemberImportService.rows(batchId, status));
    }

    @GetMapping("/import/list")
    @Operation(summary = "导入批次列表（审计）")
    @PreAuthorize("@ss.hasPermission('member:import:query')")
    public CommonResult<List<BrandMemberImportBatchDO>> list() {
        return success(brandMemberImportService.list());
    }

    private BrandMemberImportService.Report doPrecheck(String fileName, byte[] content) {
        StoreDO store = storeMapper.selectById(StoreContextHolder.getRequiredStoreId());
        return brandMemberImportService.precheck(fileName, content, store.getId(), store.getCurrency(), ZoneId.of(store.getTimezone()),
                getLoginUserId(), BusinessDayUtils.utc(Instant.now()));
    }

    /** 品牌"今天"：按品牌第一家门店的时区（会员、积分是品牌级，没有门店上下文） */
    private LocalDate brandToday() {
        ZoneId zone = storeMapper.selectList().stream().min(Comparator.comparing(StoreDO::getId))
                .map(s -> ZoneId.of(s.getTimezone())).orElse(ZoneId.of("Asia/Shanghai"));
        return LocalDate.now(zone);
    }

}
