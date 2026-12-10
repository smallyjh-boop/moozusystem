package cn.iocoder.yudao.module.karaoke.service;

import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.framework.store.core.util.StoreUtils;
import cn.iocoder.yudao.module.karaoke.framework.DeviceAuthenticator;
import jakarta.annotation.Resource;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Service;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.karaoke.enums.KaraokeErrorCodes.DEVICE_REPORT_INVALID;

/**
 * 设备接口入口：验签（签名覆盖原始请求体）→ 解析请求体 → 切到设备所属门店的上下文执行。
 * 门店上下文只来自已验签的设备记录，不信任请求里的任何门店字段。
 */
@Service
public class KaraokeDeviceApiService {

    @Resource
    private DeviceAuthenticator authenticator;
    @Resource
    private KaraokeDeviceService deviceService;

    public KaraokeDeviceService.PullResp pull(HttpServletRequest request, byte[] body) {
        DeviceAuthenticator.DeviceCall call = authenticator.authenticate(request, body);
        KaraokeDeviceService.PullReq req = parse(body, KaraokeDeviceService.PullReq.class);
        return StoreUtils.execute(call.storeId(), () -> deviceService.pull(call.device(), req));
    }

    public KaraokeDeviceService.ReportResp report(HttpServletRequest request, byte[] body) {
        DeviceAuthenticator.DeviceCall call = authenticator.authenticate(request, body);
        KaraokeDeviceService.ReportReq req = parse(body, KaraokeDeviceService.ReportReq.class);
        return StoreUtils.execute(call.storeId(), () -> deviceService.report(call.device(), req));
    }

    public KaraokeDeviceService.ScoreResp score(HttpServletRequest request, byte[] body) {
        DeviceAuthenticator.DeviceCall call = authenticator.authenticate(request, body);
        KaraokeDeviceService.ScoreReq req = parse(body, KaraokeDeviceService.ScoreReq.class);
        return StoreUtils.execute(call.storeId(), () -> deviceService.score(call.device(), req));
    }

    private static <T> T parse(byte[] body, Class<T> type) {
        try {
            T t = JsonUtils.parseObject(body, type);
            if (t == null) {
                throw exception(DEVICE_REPORT_INVALID, "请求体为空");
            }
            return t;
        } catch (RuntimeException e) {
            if (e instanceof cn.iocoder.yudao.framework.common.exception.ServiceException se) {
                throw se;
            }
            throw exception(DEVICE_REPORT_INVALID, "请求体不是合法 JSON");
        }
    }

}
