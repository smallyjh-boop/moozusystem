package cn.iocoder.yudao.module.karaoke.controller.admin;

import cn.iocoder.yudao.framework.common.pojo.CommonResult;
import cn.iocoder.yudao.module.karaoke.framework.DeviceAuthenticator;
import cn.iocoder.yudao.module.karaoke.service.KaraokeDeviceApiService;
import cn.iocoder.yudao.module.karaoke.service.KaraokeDeviceService;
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
 * 播放盒设备接口：不需要员工登录（@PermitAll），由设备签名认证（{@link DeviceAuthenticator}）。
 * 请求头带 tenant-id（芋道租户过滤器据此校验租户、设置 RLS 租户），门店由已验签的设备记录决定。
 * 本期 HTTP 长轮询；接 NATS/MQTT 后作为降级通道保留（TODO）。
 */
@Tag(name = "播放盒 - 设备接口（设备签名）")
@RestController
@RequestMapping("/karaoke/device-api")
public class KaraokeDeviceApiController {

    @Resource
    private KaraokeDeviceApiService apiService;

    @PostMapping("/pull")
    @PermitAll
    @Operation(summary = "拉取指令（长轮询）：返回已执行 seq 之后的指令，未确认的带同一指令 ID 重发；换会话时返回完整快照")
    public CommonResult<KaraokeDeviceService.PullResp> pull(HttpServletRequest request, @RequestBody byte[] body) {
        return success(apiService.pull(request, body));
    }

    @PostMapping("/report")
    @PermitAll
    @Operation(summary = "回报队列快照 + 已执行 seq（即确认），云端镜像以此为准")
    public CommonResult<KaraokeDeviceService.ReportResp> report(HttpServletRequest request, @RequestBody byte[] body) {
        return success(apiService.report(request, body));
    }

    @PostMapping("/score")
    @PermitAll
    @Operation(summary = "回报打分")
    public CommonResult<KaraokeDeviceService.ScoreResp> score(HttpServletRequest request, @RequestBody byte[] body) {
        return success(apiService.score(request, body));
    }

}
