package cn.iocoder.yudao.module.pay.controller.admin;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.module.pay.service.MoozuPayMerchantService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import lombok.Data;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.util.List;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;

/** 支付 / 团购子商户配置（品牌级，服务商模式）：密钥只写不读（界面只显示末 4 位），修改写审计 */
@Tag(name = "管理后台 - 收银商户配置")
@RestController
@RequestMapping("/pay/merchant")
@Validated
public class MoozuPayMerchantController {

    @Resource
    private MoozuPayMerchantService moozuPayMerchantService;

    @Data
    public static class SaveReq {
        /** WECHAT / ALIPAY / MEITUAN / DOUYIN */
        @NotBlank private String channel;
        /** 0 或空 = 品牌默认；门店编号 = 门店专属 */
        @PositiveOrZero private Long scopeStoreId;
        @NotBlank @Size(max = 64) private String subMchId;
        @Size(max = 64) private String subAppId;
        /** 密钥（为空保留原值；子商户号变更时须重新填写） */
        @Size(max = 256) private String secret;
        private Integer status;
        @Size(max = 255) private String remark;
    }

    @GetMapping("/list")
    @Operation(summary = "子商户配置列表（不含密钥）")
    @PreAuthorize("@ss.hasPermission('pay:merchant:query')")
    public CommonResult<List<MoozuPayMerchantService.MerchantView>> list() {
        return success(moozuPayMerchantService.list());
    }

    @PostMapping("/save")
    @Operation(summary = "保存子商户配置（密钥加密存）")
    @PreAuthorize("@ss.hasPermission('pay:merchant:update')")
    public CommonResult<MoozuPayMerchantService.MerchantView> save(@Valid @RequestBody SaveReq req) {
        return success(moozuPayMerchantService.save(req.getChannel(), req.getScopeStoreId(), req.getSubMchId(),
                req.getSubAppId(), req.getSecret(), req.getStatus(), req.getRemark()));
    }

}
