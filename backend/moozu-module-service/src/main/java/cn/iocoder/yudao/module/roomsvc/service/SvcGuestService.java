package cn.iocoder.yudao.module.roomsvc.service;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.store.core.util.StoreUtils;
import cn.iocoder.yudao.module.trade.api.CustomerRoomTokenApi;
import jakarta.annotation.Resource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.roomsvc.enums.SvcErrorCodes.GUEST_SESSION_CLOSED;
import static cn.iocoder.yudao.module.roomsvc.enums.SvcErrorCodes.GUEST_TOKEN_INVALID;

/**
 * 顾客端鉴权：统一使用顾客会话令牌（请求头 room-token，扫包房小程序码 / H5 码换取，签发与吊销见 moozu-module-app）。
 * <p>
 * 原来本模块自带的包房二维码（v1.租户.门店.包房.版本.HMAC）与 Guest-Token 已并入统一令牌（Q3）：
 * "轮换二维码使旧码失效"改为吊销包房码（/admin-api/app/scene/room/rotate）；表 moozu_svc_room_qr、moozu_svc_guest_token 废弃保留。
 * <p>
 * 点单 / 呼叫只允许在写账会话仍在消费中（OPEN）时进行：令牌在结账中仍有效（顾客要看账单、付款），但这里会拒绝点单。
 */
@Service
public class SvcGuestService {

    /** 令牌解析由 app 模块实现；单独跑本模块（测试）时可能没有，此时一律拒绝 */
    @Resource
    private ObjectProvider<CustomerRoomTokenApi> svcCustomerRoomTokenApiProvider;
    @Resource
    private SvcSessionResolver svcSessionResolver;

    /** 顾客请求的上下文：令牌 → 门店、会话 */
    public record GuestContext(Long tokenId, Long storeId, Long sessionId, Long roomId) {}

    /** 校验顾客会话令牌后在它的门店上下文里执行；写账会话已不在消费中即拒绝 */
    public <T> T withGuest(String token, java.util.function.Function<GuestContext, T> action) {
        CustomerRoomTokenApi api = svcCustomerRoomTokenApiProvider.getIfAvailable();
        if (StrUtil.isBlank(token) || api == null) {
            throw exception(GUEST_TOKEN_INVALID);
        }
        CustomerRoomTokenApi.CustomerRoomSession s = api.resolve(token.trim());
        return StoreUtils.execute(s.storeId(), () -> {
            if (svcSessionResolver.openBillingSession(s.sessionId()) == null) {
                throw exception(GUEST_SESSION_CLOSED);
            }
            return action.apply(new GuestContext(s.tokenId(), s.storeId(), s.sessionId(), s.roomId()));
        });
    }

}
