package cn.iocoder.yudao.module.edge.controller.admin;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.framework.store.core.aop.StoreRequired;
import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.module.edge.framework.GatewayAuthenticator;
import cn.iocoder.yudao.module.edge.service.EdgeSnapshotService;
import cn.iocoder.yudao.module.edge.service.EdgeSyncService;
import cn.iocoder.yudao.module.edge.service.StoreLeaseService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;

/**
 * 门店网关接口（门店级，需 tenant-id、store-id 请求头）。
 * 租约获取 / 续约 / 释放、离线命令上传都要求网关签名（见 {@link GatewayAuthenticator}）；租约查询、离线日报给后台用。
 */
@Tag(name = "管理后台 - 门店网关（租约、离线同步）")
@RestController
@RequestMapping("/edge")
@Validated
@StoreRequired
public class EdgeController {

    @Resource
    private StoreLeaseService leaseService;
    @Resource
    private EdgeSyncService syncService;
    @Resource
    private EdgeSnapshotService edgeSnapshotService;
    @Resource
    private GatewayAuthenticator authenticator;

    @PostMapping("/lease/acquire")
    @Operation(summary = "网关获取租约（返回 fencing token）")
    @PreAuthorize("@ss.hasPermission('edge:gateway:sync')")
    public CommonResult<StoreLeaseService.LeaseView> acquire(HttpServletRequest request) {
        GatewayAuthenticator.GatewayCall call = authenticate(request);
        return success(leaseService.acquire(call.gatewayId()));
    }

    @PostMapping("/lease/renew")
    @Operation(summary = "网关续约（心跳）；令牌失效时返回错误，网关须重新获取")
    @PreAuthorize("@ss.hasPermission('edge:gateway:sync')")
    public CommonResult<StoreLeaseService.LeaseView> renew(HttpServletRequest request) {
        GatewayAuthenticator.GatewayCall call = authenticate(request);
        return success(leaseService.renew(call.gatewayId(), requireToken(call)));
    }

    @PostMapping("/lease/release")
    @Operation(summary = "网关释放租约（交还云端）")
    @PreAuthorize("@ss.hasPermission('edge:gateway:sync')")
    public CommonResult<StoreLeaseService.LeaseView> release(HttpServletRequest request) {
        GatewayAuthenticator.GatewayCall call = authenticate(request);
        return success(leaseService.release(call.gatewayId(), requireToken(call)));
    }

    @GetMapping("/lease/get")
    @Operation(summary = "查询门店租约状态")
    @PreAuthorize("@ss.hasPermission('edge:lease:query')")
    public CommonResult<StoreLeaseService.LeaseView> get() {
        return success(leaseService.get());
    }

    @PostMapping("/sync/upload")
    @Operation(summary = "网关上传离线命令批次（按序号重放，幂等，返回每条结果）")
    @PreAuthorize("@ss.hasPermission('edge:gateway:sync')")
    public CommonResult<EdgeSyncService.UploadResp> upload(HttpServletRequest request,
                                                           @Valid @RequestBody EdgeSyncService.UploadReq req) {
        GatewayAuthenticator.GatewayCall call = authenticate(request);
        return success(syncService.upload(call.gatewayId(), requireToken(call), req));
    }

    @GetMapping("/sync/snapshot")
    @Operation(summary = "网关拉取本店全部未结会话与断网计价配置（须持有租约；断网收银的依据）")
    @PreAuthorize("@ss.hasPermission('edge:gateway:sync')")
    public CommonResult<EdgeSnapshotService.Snapshot> snapshot(HttpServletRequest request) {
        GatewayAuthenticator.GatewayCall call = authenticate(request);
        leaseService.checkGatewayToken(call.gatewayId(), requireToken(call));
        return success(edgeSnapshotService.snapshot());
    }

    @GetMapping("/offline-report")
    @Operation(summary = "离线营业日报（防飞单）：离线命令及结果、交易数据来源分布")
    @PreAuthorize("@ss.hasPermission('edge:lease:query')")
    public CommonResult<EdgeSyncService.OfflineReport> offlineReport(
            @RequestParam("businessDate") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate businessDate) {
        return success(syncService.offlineReport(businessDate));
    }

    private GatewayAuthenticator.GatewayCall authenticate(HttpServletRequest request) {
        return authenticator.authenticate(request, StoreContextHolder.getRequiredStoreId());
    }

    private static long requireToken(GatewayAuthenticator.GatewayCall call) {
        if (call.leaseToken() == null) {
            throw cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception(
                    cn.iocoder.yudao.module.edge.enums.EdgeErrorCodes.LEASE_TOKEN_STALE);
        }
        return call.leaseToken();
    }

}
