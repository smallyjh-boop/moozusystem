package cn.iocoder.yudao.module.roomsvc.service;

import cn.iocoder.yudao.module.roomsvc.dal.dataobject.SvcCallDO;
import cn.iocoder.yudao.module.roomsvc.dal.dataobject.SvcOrderDO;
import cn.iocoder.yudao.module.trade.service.guard.StoreLeaseWriteGuard;
import jakarta.annotation.Resource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 顾客端（免登录）门面：先校验会话令牌并进入令牌所属门店上下文，再调用业务服务；只返回给顾客看的视图（不含内部字段）。
 * 顾客端幂等键按会话隔离（g:会话编号:客户端键），别的包房猜不到、也撞不到。
 * 写入（下单、呼叫、撤回呼叫）先过门店租约守卫：店内网关离线营业中时拒绝，防止云端与网关各记一份。
 */
@Service
public class SvcGuestFacade {

    @Resource
    private SvcGuestService svcGuestService;
    @Resource
    private SvcMenuService svcMenuService;
    @Resource
    private SvcOrderService svcOrderService;
    @Resource
    private SvcCallService svcCallService;
    /** 扩展点：门店租约守卫（门店网关模块实现） */
    @Resource
    private ObjectProvider<StoreLeaseWriteGuard> svcLeaseWriteGuards;

    public record GuestLine(String productName, String specName, int quantity, long unitPrice, long amount) {}

    public record GuestOrder(Long orderId, String channel, long totalAmount, String currency, LocalDateTime placedAtUtc,
                             List<GuestLine> lines) {}

    public record GuestCall(Long callId, String callType, String status, boolean timedOut, LocalDateTime createdAtUtc) {}

    public List<SvcMenuService.MenuCategory> menu(String token) {
        return svcGuestService.withGuest(token, g -> svcMenuService.storeMenu());
    }

    public GuestOrder order(String token, List<SvcOrderService.LineInput> lines, String remark, String clientKey) {
        return svcGuestService.withGuest(token, g -> {
            checkLease();
            return toGuest(svcOrderService.place(g.sessionId(), lines, remark, SvcOrderDO.CHANNEL_GUEST, g.tokenId(), null,
                    "g:" + g.sessionId() + ":" + clientKey));
        });
    }

    public List<GuestOrder> orders(String token) {
        return svcGuestService.withGuest(token, g -> svcOrderService.listBySession(g.sessionId()).stream()
                .map(SvcGuestFacade::toGuest).toList());
    }

    public GuestCall call(String token, String callType, String note) {
        return svcGuestService.withGuest(token, g -> {
            checkLease();
            return toGuest(svcCallService.create(g.sessionId(), callType, note, "GUEST"));
        });
    }

    public List<GuestCall> calls(String token) {
        return svcGuestService.withGuest(token, g -> svcCallService.listBySession(g.sessionId()).stream()
                .map(SvcGuestFacade::toGuest).toList());
    }

    public GuestCall cancelCall(String token, Long callId) {
        return svcGuestService.withGuest(token, g -> {
            checkLease();
            return toGuest(svcCallService.cancelByGuest(callId, g.sessionId()));
        });
    }

    /** 门店租约守卫（在令牌所属门店上下文里调用） */
    private void checkLease() {
        StoreLeaseWriteGuard guard = svcLeaseWriteGuards.getIfAvailable();
        if (guard != null) {
            guard.checkCustomerWrite();
        }
    }

    static GuestOrder toGuest(SvcOrderService.OrderView v) {
        SvcOrderDO o = v.getOrder();
        return new GuestOrder(o.getId(), o.getChannel(), o.getTotalAmount(), o.getCurrency(), o.getPlacedAtUtc(),
                v.getLines().stream().map(l -> new GuestLine(l.getProductName(), l.getSpecName(), l.getQuantity(),
                        l.getUnitPrice(), l.getAmount())).toList());
    }

    static GuestCall toGuest(SvcCallDO c) {
        return new GuestCall(c.getId(), c.getCallType(), c.getStatus(), Boolean.TRUE.equals(c.getTimedOut()), c.getCreatedAtUtc());
    }

}
