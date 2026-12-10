package cn.iocoder.yudao.module.roomsvc.controller.admin;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.store.core.aop.StoreRequired;
import cn.iocoder.yudao.module.roomsvc.service.CorpCreditService;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillPaymentDO;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.Data;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;

/**
 * 结账挂账（门店级，需 store-id）：以 CORPORATE_CREDIT 方式收款（交易模块扩展收款方式），额度条件原子扣减。
 */
@Tag(name = "管理后台 - 结账挂账（门店）")
@RestController
@RequestMapping("/service/corp")
@Validated
@StoreRequired
public class SvcCorpChargeController {

    @Resource
    private CorpCreditService corpCreditService;

    @Data
    public static class ChargeReq {
        @NotNull private Long billId;
        @NotNull private Long customerId;
        @NotNull private Long signerId;
        @Positive private long amount;
        @NotBlank @Size(max = 64) private String idempotencyKey;
    }

    @PostMapping("/charge-bill")
    @Operation(summary = "结账挂账（账单须在结账中；可与现金等混合多笔收款）")
    @PreAuthorize("@ss.hasPermission('service:corp:charge')")
    public CommonResult<BillPaymentDO> charge(@Valid @RequestBody ChargeReq req) {
        return success(corpCreditService.chargeBill(req.getBillId(), req.getCustomerId(), req.getSignerId(), req.getAmount(),
                getLoginUserId(), req.getIdempotencyKey()));
    }

}
