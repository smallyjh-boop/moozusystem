package cn.iocoder.yudao.module.roomsvc.controller.admin;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.module.roomsvc.dal.dataobject.CorpChargeDO;
import cn.iocoder.yudao.module.roomsvc.dal.dataobject.CorpRepaymentDO;
import cn.iocoder.yudao.module.roomsvc.dal.dataobject.CorpStatementDO;
import cn.iocoder.yudao.module.roomsvc.service.CorpCreditService;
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

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;

/**
 * 企业挂账（品牌级，不需要 store-id）：单位、签单人、挂账记录、月结对账单、还款核销。
 * 结账挂账是门店级操作，见 SvcCorpChargeController。
 */
@Tag(name = "管理后台 - 企业挂账（品牌级）")
@RestController
@RequestMapping("/service/corp")
@Validated
public class SvcCorpController {

    @Resource
    private CorpCreditService corpCreditService;

    @Data
    public static class CustomerReq {
        private Long id;
        @NotBlank @Size(max = 32) private String code;
        @NotBlank @Size(max = 128) private String name;
        @PositiveOrZero private long creditLimit;
        @NotBlank @Pattern(regexp = "^[A-Z]{3}$") private String currency;
        @Min(0) @Max(365) private int termDays = 30;
        @Size(max = 64) private String contactName;
        @Pattern(regexp = "^\\d{1,4}$") private String contactCountryCode;
        @Pattern(regexp = "^\\d{5,15}$") private String contactMobile;
        @Min(0) @Max(1) private int status;
        @Size(max = 255) private String remark;
    }

    @Data
    public static class SignerReq {
        private Long id;
        @NotNull private Long customerId;
        @NotBlank @Size(max = 64) private String name;
        @Pattern(regexp = "^\\d{1,4}$") private String countryCode;
        @Pattern(regexp = "^\\d{5,15}$") private String mobile;
        @Min(0) @Max(1) private int status;
    }

    @Data
    public static class RepayReq {
        @NotNull private Long customerId;
        @Positive private long amount;
        /** TRANSFER 转账 / CASH 现金 / OTHER */
        @Size(max = 16) private String method;
        @Size(max = 64) private String reference;
        @Size(max = 255) private String remark;
        @NotBlank @Size(max = 64) private String idempotencyKey;
    }

    @PostMapping("/customer/save")
    @Operation(summary = "新增 / 修改挂账单位（额度不能调到低于已用额度）")
    @PreAuthorize("@ss.hasPermission('service:corp:save')")
    public CommonResult<CorpCreditService.CustomerView> saveCustomer(@Valid @RequestBody CustomerReq req) {
        return success(corpCreditService.saveCustomer(req.getId(), new CorpCreditService.CustomerCmd(req.getCode(), req.getName(),
                req.getCreditLimit(), req.getCurrency(), req.getTermDays(), req.getContactName(), req.getContactCountryCode(),
                req.getContactMobile(), req.getStatus(), req.getRemark())));
    }

    @GetMapping("/customer/list")
    @Operation(summary = "挂账单位列表（含可用额度、签单人）")
    @PreAuthorize("@ss.hasPermission('service:corp:query')")
    public CommonResult<List<CorpCreditService.CustomerView>> customers() {
        return success(corpCreditService.listCustomers());
    }

    @GetMapping("/customer/get")
    @Operation(summary = "挂账单位详情")
    @PreAuthorize("@ss.hasPermission('service:corp:query')")
    public CommonResult<CorpCreditService.CustomerView> customer(@RequestParam("id") Long id) {
        return success(corpCreditService.customer(id));
    }

    @PostMapping("/signer/save")
    @Operation(summary = "新增 / 修改签单人")
    @PreAuthorize("@ss.hasPermission('service:corp:save')")
    public CommonResult<CorpCreditService.SignerView> saveSigner(@Valid @RequestBody SignerReq req) {
        return success(corpCreditService.saveSigner(req.getId(), req.getCustomerId(), req.getName(), req.getCountryCode(),
                req.getMobile(), req.getStatus()));
    }

    @GetMapping("/charge/list")
    @Operation(summary = "挂账记录（按营业日区间）")
    @PreAuthorize("@ss.hasPermission('service:corp:query')")
    public CommonResult<List<CorpChargeDO>> charges(@RequestParam("customerId") Long customerId,
            @RequestParam(value = "from", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(value = "to", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return success(corpCreditService.charges(customerId, from, to));
    }

    @PostMapping("/statement/generate")
    @Operation(summary = "生成 / 刷新月结对账单（period = yyyy-MM，幂等）")
    @PreAuthorize("@ss.hasPermission('service:corp:statement')")
    public CommonResult<CorpCreditService.StatementView> generate(@RequestParam("customerId") Long customerId,
                                                                 @RequestParam("period") String period) {
        return success(corpCreditService.generateStatement(customerId, period));
    }

    @GetMapping("/statement/list")
    @Operation(summary = "单位的月结对账单")
    @PreAuthorize("@ss.hasPermission('service:corp:query')")
    public CommonResult<List<CorpStatementDO>> statements(@RequestParam("customerId") Long customerId) {
        return success(corpCreditService.statements(customerId));
    }

    @GetMapping("/statement/get")
    @Operation(summary = "对账单详情（含挂账明细）")
    @PreAuthorize("@ss.hasPermission('service:corp:query')")
    public CommonResult<CorpCreditService.StatementView> statement(@RequestParam("id") Long id) {
        return success(corpCreditService.statement(id));
    }

    @PostMapping("/repay")
    @Operation(summary = "登记还款（按挂账先后核销，释放额度）")
    @PreAuthorize("@ss.hasPermission('service:corp:repay')")
    public CommonResult<CorpCreditService.RepaymentView> repay(@Valid @RequestBody RepayReq req) {
        return success(corpCreditService.repay(req.getCustomerId(), req.getAmount(), req.getMethod(), req.getReference(),
                req.getRemark(), getLoginUserId(), req.getIdempotencyKey()));
    }

    @GetMapping("/repayment/list")
    @Operation(summary = "还款记录")
    @PreAuthorize("@ss.hasPermission('service:corp:query')")
    public CommonResult<List<CorpRepaymentDO>> repayments(@RequestParam("customerId") Long customerId) {
        return success(corpCreditService.repayments(customerId));
    }

}
