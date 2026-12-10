package cn.iocoder.yudao.module.audit.controller.admin;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.store.core.web.StoreAccessChecker;
import cn.iocoder.yudao.module.audit.service.report.BrandReportService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;

/** 多门店汇总（品牌级，不带 store-id）：只汇总当前用户可访问的门店 */
@Tag(name = "管理后台 - 报表：多门店汇总")
@RestController
@RequestMapping("/report/brand")
@Validated
public class BrandReportController {

    @Resource
    private BrandReportService brandReportService;
    @Resource
    private StoreAccessChecker storeAccessChecker;

    @GetMapping("/summary")
    @Operation(summary = "我可访问的门店在区间内的汇总（按门店、按币种合计；最多 92 天）")
    @PreAuthorize("@ss.hasPermission('report:brand:query')")
    public CommonResult<BrandReportService.BrandSummary> summary(
            @RequestParam("from") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam("to") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(value = "storeIds", required = false) List<Long> storeIds) {
        return success(brandReportService.summary(storeAccessChecker.getAccessibleStoreIds(getLoginUserId()), storeIds,
                from, to));
    }

}
