package cn.iocoder.yudao.module.app.service;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.framework.store.core.util.StoreUtils;
import cn.iocoder.yudao.module.app.service.MiniPayService.OrderView;
import cn.iocoder.yudao.module.app.service.MiniPayService.PrepayResult;
import cn.iocoder.yudao.module.app.service.MiniTokenService.MemberPrincipal;
import cn.iocoder.yudao.module.app.wechat.WxMiniClient;
import cn.iocoder.yudao.module.pay.api.PayBizHandler;
import cn.iocoder.yudao.module.pay.dal.dataobject.MoozuPayOrderDO;
import cn.iocoder.yudao.module.pay.service.MoozuPayMerchantService;
import cn.iocoder.yudao.module.pay.service.MoozuPayOrderService;
import cn.iocoder.yudao.module.roomsvc.dal.dataobject.ReservationDO;
import cn.iocoder.yudao.module.roomsvc.service.OnlineReservationService;
import cn.iocoder.yudao.module.roomsvc.service.deposit.OnlineDepositRefunder;
import jakarta.annotation.Resource;
import org.springframework.context.annotation.Lazy;
import org.springframework.stereotype.Service;

import java.util.List;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.app.enums.MiniAppErrorCodes.*;

/**
 * 预订定金的小程序支付：与小程序付账单（{@link MiniPayService}）同一套收银通道——同一张支付单表、同一回调入口与验签、
 * 同一查询补单、对账；区别只是没有账单（支付单 biz_type = RSV_DEPOSIT、biz_id = 预订编号）。
 * <ul>
 *     <li>金额、币种只取预订记录，不收前端金额；同一预订同时只有一张支付中的单</li>
 *     <li>钱到了但预订已释放：还有房就重新占上，否则原路全额退款（{@link OnlineReservationService#onDepositPaid}）</li>
 *     <li>取消 / 未抵扣退定金：先随预订状态同事务登记，提交后调通道，失败由 {@code ReservationAutoJob} 重试</li>
 * </ul>
 */
@Service
public class CustomerReservationPayService implements PayBizHandler, OnlineDepositRefunder {

    public static final String BIZ_TYPE = "RSV_DEPOSIT";

    @Resource
    private OnlineReservationService onlineReservationService;
    @Resource
    @Lazy
    private MoozuPayOrderService moozuPayOrderService;
    @Resource
    private MoozuPayMerchantService moozuPayMerchantService;
    @Resource
    private MiniPayService miniPayService;
    @Resource
    private WxMiniClient miniWxClient;

    /** 当前门店能否线上收定金（有启用的微信子商户）；门店上下文 */
    public boolean canPay() {
        try {
            return moozuPayMerchantService.resolve(MiniPayService.CHANNEL, StoreContextHolder.getRequiredStoreId()) != null;
        } catch (cn.iocoder.yudao.framework.common.exception.ServiceException e) {
            return false;
        }
    }

    /** 下单并返回调起参数；仍在支付中的重复调用返回同一张单 */
    public PrepayResult prepay(MemberPrincipal p, Long reservationId) {
        if (StrUtil.isBlank(p.openId()) && !"MOCK".equals(miniPayService.gatewayCode())) {
            throw exception(PAY_NEED_OPENID);
        }
        ReservationDO r = onlineReservationService.requirePayable(p.accountId(), reservationId);
        return StoreUtils.execute(r.getStoreId(), () -> {
            MoozuPayOrderService.JsapiOrder jo = moozuPayOrderService.createBizJsapi(BIZ_TYPE, r.getId(),
                    "预订定金 " + r.getReservationNo(), r.getDepositAmount(), r.getCurrency(), MiniPayService.CHANNEL,
                    miniWxClient.appId(), StrUtil.blankToDefault(p.openId(), "mock-openid"));
            return MiniPayService.prepayResult(jo);
        });
    }

    /** 最近一张定金支付单的状态（前端调起支付后轮询）；仍在支付中就主动向通道查一次，不干等回调。没有支付单返回 null */
    public OrderView order(MemberPrincipal p, Long reservationId) {
        ReservationDO r = onlineReservationService.requireMine(p.accountId(), reservationId);
        return StoreUtils.execute(r.getStoreId(), () -> {
            MoozuPayOrderDO o = latest(r.getId());
            if (o == null) {
                return null;
            }
            boolean pending = "PAYING".equals(o.getStatus()) || "PENDING".equals(o.getApplyStatus());
            return MiniPayService.view(pending ? moozuPayOrderService.sync(o.getOrderNo()) : o);
        });
    }

    /** 调试：模拟顾客付款成功（仅模拟通道），走与真实回调同一入口 */
    public OrderView mockPaySuccess(MemberPrincipal p, Long reservationId) {
        ReservationDO r = onlineReservationService.requireMine(p.accountId(), reservationId);
        return StoreUtils.execute(r.getStoreId(), () -> {
            MoozuPayOrderDO o = latest(r.getId());
            if (o == null) {
                throw exception(PAY_ORDER_NOT_EXISTS);
            }
            return miniPayService.mockNotify(o);
        });
    }

    private MoozuPayOrderDO latest(Long reservationId) {
        List<MoozuPayOrderDO> orders = moozuPayOrderService.listByBiz(BIZ_TYPE, reservationId);
        return orders.isEmpty() ? null : orders.get(orders.size() - 1);
    }

    /** 本店定金支付单收尾（定时任务）：补单、已释放 / 已取消的关单（通道已付则入账或退款）、退款重试 */
    public int syncStore() {
        return moozuPayOrderService.syncBiz(BIZ_TYPE, o -> onlineReservationService.awaitingDeposit(o.getBizId()));
    }

    // ==================== PayBizHandler ====================

    @Override
    public String bizType() {
        return BIZ_TYPE;
    }

    @Override
    public void onPaid(Long bizId, String orderNo, String channel, long amount) {
        onlineReservationService.onDepositPaid(bizId, orderNo, channel, amount);
    }

    @Override
    public String reconcile(Long bizId, String orderNo, long amount, String refundStatus) {
        return onlineReservationService.reconcileDeposit(bizId, orderNo, amount, refundStatus);
    }

    // ==================== OnlineDepositRefunder ====================

    @Override
    public boolean supports(String depositMethod) {
        return MiniPayService.CHANNEL.equals(depositMethod);
    }

    @Override
    public void begin(String paymentRef, String reason) {
        moozuPayOrderService.beginBizRefund(paymentRef, reason);
    }

    @Override
    public void run(String paymentRef) {
        moozuPayOrderService.runBizRefund(paymentRef);
    }

}
