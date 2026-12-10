package cn.iocoder.yudao.module.audit.controller.admin;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.store.core.aop.StoreRequired;
import cn.iocoder.yudao.module.audit.dal.dataobject.AuthGrantDO;
import cn.iocoder.yudao.module.audit.dal.dataobject.SensitiveOpLogDO;
import cn.iocoder.yudao.module.audit.dal.mysql.SensitiveOpLogMapper;
import cn.iocoder.yudao.module.audit.service.auth.AuditAuthService;
import cn.iocoder.yudao.module.trade.service.guard.SensitiveOperationGuard.OpType;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import lombok.Data;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;

/**
 * 经理授权（门店级，需 store-id）：经理手机端生成一次性授权码 / 审批远程申请；店员发起远程申请。
 * 店员做敏感操作时在请求头带 X-Moozu-Auth-Code（授权码）或 X-Moozu-Auth-Grant（已批准的审批单号）。
 */
@Tag(name = "管理后台 - 防飞单：经理授权")
@RestController
@RequestMapping("/audit/auth")
@Validated
@StoreRequired
public class AuditAuthController {

    @Resource
    private AuditAuthService auditAuthService;
    @Resource
    private SensitiveOpLogMapper sensitiveOpLogMapper;

    @Data
    public static class GenerateReq {
        @NotEmpty private Set<OpType> opTypes;
        /** 单次操作金额上限（最小货币单位） */
        @PositiveOrZero private long maxAmount;
        /** 有效期（分钟），为空用配置 audit.auth.codeTtlMinutes */
        @Min(1) @Max(60) private Integer ttlMinutes;
        /** 可选：只能用于指定单据 */
        @Size(max = 32) private String refType;
        private Long refId;
        @Size(max = 255) private String note;
    }

    @Data
    public static class RemoteReq {
        @NotNull private OpType opType;
        @PositiveOrZero private long amount;
        @Size(max = 32) private String refType;
        private Long refId;
        @NotBlank @Size(max = 255) private String reason;
    }

    @Data
    public static class DecideReq {
        @NotNull private Long id;
        private boolean approve;
        /** 可下调金额上限 */
        @PositiveOrZero private Long maxAmount;
        @Size(max = 255) private String note;
    }

    @PostMapping("/code/generate")
    @Operation(summary = "经理生成一次性授权码（绑定操作类型、金额上限、可选单据；短时有效；明文只返回这一次）")
    @PreAuthorize("@ss.hasPermission('audit:auth:grant')")
    public CommonResult<AuditAuthService.GeneratedCode> generate(@Valid @RequestBody GenerateReq req) {
        return success(auditAuthService.generateCode(req.getOpTypes(), req.getMaxAmount(), req.getTtlMinutes(),
                req.getRefType(), req.getRefId(), req.getNote(), getLoginUserId()));
    }

    @PostMapping("/code/revoke")
    @Operation(summary = "撤销未使用的授权码 / 审批单")
    @PreAuthorize("@ss.hasPermission('audit:auth:grant')")
    public CommonResult<Boolean> revoke(@RequestParam("id") Long id) {
        auditAuthService.revoke(id);
        return success(true);
    }

    @PostMapping("/remote/request")
    @Operation(summary = "店员发起远程审批（操作类型、金额、单据、原因）")
    @PreAuthorize("@ss.hasPermission('audit:auth:request')")
    public CommonResult<AuthGrantDO> request(@Valid @RequestBody RemoteReq req) {
        return success(auditAuthService.requestRemote(req.getOpType(), req.getAmount(), req.getRefType(), req.getRefId(),
                req.getReason(), getLoginUserId()));
    }

    @GetMapping("/remote/pending")
    @Operation(summary = "经理手机端：待审批列表")
    @PreAuthorize("@ss.hasPermission('audit:auth:grant')")
    public CommonResult<List<AuthGrantDO>> pending() {
        return success(auditAuthService.listPending());
    }

    @PostMapping("/remote/decide")
    @Operation(summary = "经理批准 / 拒绝远程申请（不能审批自己的申请）")
    @PreAuthorize("@ss.hasPermission('audit:auth:grant')")
    public CommonResult<AuthGrantDO> decide(@Valid @RequestBody DecideReq req) {
        return success(auditAuthService.decide(req.getId(), req.isApprove(), req.getMaxAmount(), req.getNote(),
                getLoginUserId()));
    }

    @GetMapping("/grant/get")
    @Operation(summary = "查看授权单 / 审批单状态（申请人轮询）")
    @PreAuthorize("@ss.hasAnyPermissions('audit:auth:query', 'audit:auth:request')")
    public CommonResult<AuthGrantDO> get(@RequestParam("id") Long id) {
        return success(auditAuthService.get(id));
    }

    @GetMapping("/grant/list")
    @Operation(summary = "按营业日查询授权码 / 审批单（不含授权码明文）")
    @PreAuthorize("@ss.hasPermission('audit:auth:query')")
    public CommonResult<List<AuthGrantDO>> list(
            @RequestParam("businessDate") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate businessDate) {
        return success(auditAuthService.listByBusinessDate(businessDate));
    }

    @GetMapping("/op-log/list")
    @Operation(summary = "按营业日查询敏感操作审计（放行与被拒）")
    @PreAuthorize("@ss.hasPermission('audit:op-log:query')")
    public CommonResult<List<SensitiveOpLogDO>> opLogs(
            @RequestParam("businessDate") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate businessDate) {
        return success(sensitiveOpLogMapper.selectListByBusinessDate(businessDate));
    }

}
