package cn.iocoder.yudao.module.clock.controller.admin;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.store.core.aop.StoreRequired;
import cn.iocoder.yudao.module.clock.service.ClockOvertimeOfferService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;

/** 管理后台 - 超时转加钟（E4）：系统每分钟自动扫描；这里供店员立即扫描本店（也用于端到端） */
@Tag(name = "管理后台 - 钟房超时转加钟")
@RestController
@RequestMapping("/clock/overtime")
@Validated
@StoreRequired
public class ClockOvertimeController {

    @Resource
    private ClockOvertimeOfferService clockOvertimeOfferService;

    @PostMapping("/scan")
    @Operation(summary = "立即扫描本店超时未下钟的钟并向顾客发起加钟确认（须开启 clock.overtime.offerExtension；幂等）")
    @PreAuthorize("@ss.hasPermission('clock:extension:request')")
    public CommonResult<List<ClockOvertimeOfferService.Offer>> scan() {
        return success(clockOvertimeOfferService.scanCurrentStore());
    }

}
