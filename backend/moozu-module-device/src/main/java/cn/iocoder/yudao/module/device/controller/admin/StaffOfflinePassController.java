package cn.iocoder.yudao.module.device.controller.admin;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.store.core.aop.StoreRequired;
import cn.iocoder.yudao.module.device.service.GatewayStaffPassService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import lombok.Data;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUser;

/**
 * 员工断网凭证（门店级，需 store-id）：登录即可调用，只签给自己、只签当前门店，凭证内容按本人真实权限；
 * 没有任何断网可用的权限、门店没有网关时返回 null。
 */
@Tag(name = "管理后台 - 员工断网凭证")
@RestController
@RequestMapping("/device/staff-offline-pass")
@Validated
@StoreRequired
public class StaffOfflinePassController {

    @Resource
    private GatewayStaffPassService gatewayStaffPassService;

    @Data
    public static class IssueReq {
        /** 当前页面来源（location.origin），网络恢复后网关页自动返回用；小程序不传 */
        @Size(max = 128) private String returnOrigin;
    }

    @PostMapping("/issue")
    @Operation(summary = "签发本人在当前门店的断网凭证（门店没有网关 / 没有相关权限返回 null）")
    public CommonResult<GatewayStaffPassService.Issued> issue(@Valid @RequestBody IssueReq req) {
        return success(gatewayStaffPassService.issue(getLoginUser(), req.getReturnOrigin(), System.currentTimeMillis()));
    }

}
