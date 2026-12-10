package cn.iocoder.yudao.module.roomsvc.controller.admin;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.store.core.aop.StoreRequired;
import cn.iocoder.yudao.module.roomsvc.dal.dataobject.WineLogDO;
import cn.iocoder.yudao.module.roomsvc.service.WineService;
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
 * 存取酒（门店级，需 store-id）：存酒、取酒、延期、过期处理、按会员 / 手机号查、门店台账。手机号只返回脱敏值。
 */
@Tag(name = "管理后台 - 存取酒")
@RestController
@RequestMapping("/service/wine")
@Validated
@StoreRequired
public class SvcWineController {

    @Resource
    private WineService wineService;

    @Data
    public static class DepositReq {
        private Long memberId;
        @Pattern(regexp = "^\\d{1,4}$") private String countryCode;
        @Pattern(regexp = "^\\d{5,15}$") private String mobile;
        @NotBlank @Size(max = 64) private String productName;
        @Size(max = 16) private String unit;
        @Min(1) @Max(999) private int quantity = 1;
        /** 门店当地日期；为空 = 存入营业日 + service.wine.defaultKeepDays */
        private LocalDate expireDate;
        @Size(max = 512) private String photoUrl;
        @Size(max = 255) private String remark;
        @NotBlank @Size(max = 64) private String idempotencyKey;
    }

    @Data
    public static class TakeReq {
        @NotNull private Long wineId;
        @Min(1) @Max(999) private int quantity = 1;
        /** 取酒时的开台会话（可空） */
        private Long sessionId;
        @NotBlank @Size(max = 64) private String idempotencyKey;
    }

    @Data
    public static class ExtendReq {
        @NotNull private Long wineId;
        @NotNull private LocalDate expireDate;
    }

    @Data
    public static class DisposeReq {
        @NotNull private Long wineId;
        @NotBlank @Size(max = 200) private String reason;
    }

    @PostMapping("/deposit")
    @Operation(summary = "存酒（按会员或手机号）")
    @PreAuthorize("@ss.hasPermission('service:wine:operate')")
    public CommonResult<WineService.WineView> deposit(@Valid @RequestBody DepositReq req) {
        return success(wineService.deposit(req.getMemberId(), req.getCountryCode(), req.getMobile(), req.getProductName(),
                req.getUnit(), req.getQuantity(), req.getExpireDate(), req.getPhotoUrl(), req.getRemark(), getLoginUserId(),
                req.getIdempotencyKey()));
    }

    @PostMapping("/take")
    @Operation(summary = "取酒（剩余数量条件原子扣减）")
    @PreAuthorize("@ss.hasPermission('service:wine:operate')")
    public CommonResult<WineService.WineView> take(@Valid @RequestBody TakeReq req) {
        return success(wineService.take(req.getWineId(), req.getQuantity(), req.getSessionId(), getLoginUserId(),
                req.getIdempotencyKey()));
    }

    @PostMapping("/extend")
    @Operation(summary = "延期")
    @PreAuthorize("@ss.hasPermission('service:wine:operate')")
    public CommonResult<WineService.WineView> extend(@Valid @RequestBody ExtendReq req) {
        return success(wineService.extend(req.getWineId(), req.getExpireDate(), getLoginUserId()));
    }

    @PostMapping("/process-expired")
    @Operation(summary = "过期收敛：到期日已过的寄存转为过期（查询时也会自动收敛）")
    @PreAuthorize("@ss.hasPermission('service:wine:dispose')")
    public CommonResult<Integer> processExpired() {
        return success(wineService.processExpired());
    }

    @PostMapping("/dispose")
    @Operation(summary = "过期酒处理（报损 / 自用等，原因写台账）")
    @PreAuthorize("@ss.hasPermission('service:wine:dispose')")
    public CommonResult<WineService.WineView> dispose(@Valid @RequestBody DisposeReq req) {
        return success(wineService.dispose(req.getWineId(), req.getReason(), getLoginUserId()));
    }

    @GetMapping("/search")
    @Operation(summary = "按会员 / 手机号 / 状态查本店存酒")
    @PreAuthorize("@ss.hasPermission('service:wine:query')")
    public CommonResult<List<WineService.WineView>> search(@RequestParam(value = "memberId", required = false) Long memberId,
                                                           @RequestParam(value = "countryCode", required = false) String countryCode,
                                                           @RequestParam(value = "mobile", required = false) String mobile,
                                                           @RequestParam(value = "status", required = false) String status) {
        return success(wineService.search(memberId, countryCode, mobile, status));
    }

    @GetMapping("/get")
    @Operation(summary = "存酒详情（含台账）")
    @PreAuthorize("@ss.hasPermission('service:wine:query')")
    public CommonResult<WineService.WineView> get(@RequestParam("id") Long id) {
        return success(wineService.get(id));
    }

    @GetMapping("/ledger")
    @Operation(summary = "门店存取酒台账（按营业日）")
    @PreAuthorize("@ss.hasPermission('service:wine:query')")
    public CommonResult<List<WineLogDO>> ledger(
            @RequestParam("businessDate") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate businessDate) {
        return success(wineService.ledger(businessDate));
    }

}
