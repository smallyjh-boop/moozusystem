package cn.iocoder.yudao.module.pay.controller.admin;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.store.core.aop.StoreRequired;
import cn.iocoder.yudao.module.pay.dal.dataobject.MoozuPayPrintJobDO;
import cn.iocoder.yudao.module.pay.service.MoozuPrintService;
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

import java.util.List;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;

/** 小票打印（门店级）：预览、打印（经设备通道下发打印机）、重打、模板（品牌级） */
@Tag(name = "管理后台 - 收银打印")
@RestController
@RequestMapping("/pay/print")
@Validated
@StoreRequired
public class MoozuPrintController {

    @Resource
    private MoozuPrintService moozuPrintService;

    @Data
    public static class PrintReq {
        /** SETTLE_BILL 结账单 / RECEIPT 收款小票（refId = 账单编号）/ SHIFT 交班单（refId = 班次编号） */
        @NotBlank private String templateType;
        @NotNull private Long refId;
        /** 指定打印机；为空用本店第一台前台打印机，没有打印机则只生成预览 */
        private Long deviceId;
    }

    @Data
    public static class TemplateReq {
        @NotBlank private String templateType;
        @NotBlank @Size(max = 4000) private String content;
    }

    @GetMapping("/preview")
    @Operation(summary = "预览（不下发）")
    @PreAuthorize("@ss.hasPermission('pay:print:query')")
    public CommonResult<MoozuPrintService.Rendered> preview(@RequestParam("templateType") String templateType,
                                                            @RequestParam("refId") Long refId) {
        return success(moozuPrintService.preview(templateType, refId));
    }

    @PostMapping("/print")
    @Operation(summary = "打印")
    @PreAuthorize("@ss.hasPermission('pay:print:print')")
    public CommonResult<MoozuPayPrintJobDO> print(@Valid @RequestBody PrintReq req) {
        return success(moozuPrintService.print(req.getTemplateType(), req.getRefId(), req.getDeviceId()));
    }

    @PostMapping("/resend")
    @Operation(summary = "重打（同一消息 ID）")
    @PreAuthorize("@ss.hasPermission('pay:print:print')")
    public CommonResult<MoozuPayPrintJobDO> resend(@RequestParam("jobId") Long jobId) {
        return success(moozuPrintService.resend(jobId));
    }

    @GetMapping("/job/get")
    @Operation(summary = "打印任务")
    @PreAuthorize("@ss.hasPermission('pay:print:query')")
    public CommonResult<MoozuPayPrintJobDO> job(@RequestParam("id") Long id) {
        return success(moozuPrintService.getJob(id));
    }

    @GetMapping("/template/list")
    @Operation(summary = "模板（品牌级；未自定义的返回内置默认）")
    @PreAuthorize("@ss.hasPermission('pay:print:query')")
    public CommonResult<List<MoozuPrintService.TemplateView>> templates() {
        return success(moozuPrintService.listTemplates());
    }

    @PostMapping("/template/save")
    @Operation(summary = "保存模板（${变量} 占位，未知变量报错）")
    @PreAuthorize("@ss.hasPermission('pay:print:template')")
    public CommonResult<MoozuPrintService.TemplateView> saveTemplate(@Valid @RequestBody TemplateReq req) {
        return success(moozuPrintService.saveTemplate(req.getTemplateType(), req.getContent()));
    }

}
