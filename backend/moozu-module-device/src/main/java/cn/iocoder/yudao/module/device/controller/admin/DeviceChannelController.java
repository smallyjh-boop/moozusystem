package cn.iocoder.yudao.module.device.controller.admin;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.module.device.framework.DeviceSignatureVerifier;
import cn.iocoder.yudao.module.device.service.DeviceUplinkService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.annotation.Resource;
import jakarta.annotation.security.PermitAll;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import static cn.iocoder.yudao.framework.common.pojo.CommonResult.success;

/**
 * 设备接口（HTTP 长轮询通道）：不需要员工登录（@PermitAll），由设备签名认证（{@link DeviceSignatureVerifier}）。
 * 请求头带 tenant-id（芋道租户过滤器据此校验租户、设置 RLS 租户），门店由 X-Device-Store + 已验签的设备记录决定
 * （验签后由 DeviceUplinkService 切换到设备所属门店上下文，所以这里不加 @StoreRequired）。
 * 请求体按原始字节接收（签名覆盖原文），验签后再解析。协议见 docs/device-protocol.md。
 */
@Tag(name = "设备 - 设备通道（设备签名）")
@RestController
@RequestMapping("/device/channel")
public class DeviceChannelController {

    @Resource
    private DeviceUplinkService uplinkService;

    @PostMapping("/poll")
    @PermitAll
    @Operation(summary = "长轮询：取本设备及代管下级的待下发期望状态（新版本或对账重发）与事件；同时是心跳")
    public CommonResult<DeviceUplinkService.PollResp> poll(HttpServletRequest request,
                                                           @RequestBody(required = false) byte[] body) {
        return success(uplinkService.pollHttp(request, body));
    }

    @PostMapping("/report")
    @PermitAll
    @Operation(summary = "上报实际状态（本设备或代管下级），继电器的通电变化写通电区间")
    public CommonResult<DeviceUplinkService.ReportResp> report(HttpServletRequest request,
                                                               @RequestBody(required = false) byte[] body) {
        return success(uplinkService.reportHttp(request, body));
    }

    @PostMapping("/heartbeat")
    @PermitAll
    @Operation(summary = "心跳（可带固件版本、在线的下级）")
    public CommonResult<DeviceUplinkService.HeartbeatResp> heartbeat(HttpServletRequest request,
                                                                     @RequestBody(required = false) byte[] body) {
        return success(uplinkService.heartbeatHttp(request, body));
    }

    @PostMapping("/uplink")
    @PermitAll
    @Operation(summary = "上行业务事件（按消息 ID 去重）")
    public CommonResult<DeviceUplinkService.UplinkResp> uplink(HttpServletRequest request,
                                                               @RequestBody(required = false) byte[] body) {
        return success(uplinkService.uplinkHttp(request, body));
    }

}
