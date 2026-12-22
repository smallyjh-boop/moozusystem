package cn.iocoder.yudao.module.app.service;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.module.app.service.MiniTokenService.RoomPrincipal;
import cn.iocoder.yudao.module.app.wechat.WxMiniClient;
import cn.iocoder.yudao.module.pay.channel.MoozuChannelModels.MerchantCredential;
import cn.iocoder.yudao.module.pay.channel.mock.MockPayPlatform;
import cn.iocoder.yudao.module.pay.dal.dataobject.MoozuPayOrderDO;
import cn.iocoder.yudao.module.pay.framework.MoozuPayMethods;
import cn.iocoder.yudao.module.pay.service.MoozuPayMerchantService;
import cn.iocoder.yudao.module.pay.service.MoozuPayOrderService;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillDO;
import cn.iocoder.yudao.module.trade.service.bill.BillService;
import jakarta.annotation.Resource;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.app.enums.MiniAppErrorCodes.*;

/**
 * 小程序内付账单（Q3 起走收银模块的统一支付通道 MoozuPay，支付方式 JSAPI）：
 * <ol>
 *     <li>店员先"开始结账"，账单 SETTLING 后顾客才能付；金额 = 应收 − 已付 − 支付中（后端算，不收前端金额）</li>
 *     <li>下单：{@link MoozuPayOrderService#createJsapi}（幂等键 c&lt;令牌&gt;:&lt;前端键&gt;）→ 返回 wx.requestPayment 参数</li>
 *     <li>回调 / 查询补单 / 入账 / 账单已不能入账时原路自动退款 / 退款 / 交班汇总 / 对账，全部由收银模块处理，
 *     与收银台主扫、被扫同一张支付单表</li>
 * </ol>
 */
@Service
@Slf4j
public class MiniPayService {

    /** 小程序付款用微信通道 */
    public static final String CHANNEL = MoozuPayMethods.WECHAT;

    @Resource
    private MoozuPayOrderService moozuPayOrderService;
    @Resource
    private MoozuPayMerchantService moozuPayMerchantService;
    @Resource
    private ObjectProvider<MockPayPlatform> appMockPayPlatformProvider;
    @Resource
    private BillService billService;
    @Resource
    private WxMiniClient miniWxClient;

    @Data
    public static class PrepayResult {
        private String orderNo;
        private long amount;
        private String currency;
        private String status;
        /** wx.requestPayment 参数（timeStamp / nonceStr / package / signType / paySign；模拟通道带 mock=true） */
        private Map<String, String> params;
    }

    @Data
    public static class OrderView {
        private String orderNo;
        private long amount;
        private String currency;
        /** PAYING / SUCCESS / CLOSED / FAILED */
        private String status;
        /** NONE / PENDING / APPLIED / REJECTED */
        private String applyStatus;
        private boolean applied;
        /** 账单已不能入账、已原路退款时的退款单号 */
        private String autoRefundNo;
    }

    /** 当前支付通道：MOCK（收银模块模拟通道）/ WXPAY */
    public String gatewayCode() {
        return appMockPayPlatformProvider.getIfAvailable() != null ? "MOCK" : "WXPAY";
    }

    public PrepayResult prepay(RoomPrincipal p, String idempotencyKey) {
        if (StrUtil.isBlank(p.openId()) && !"MOCK".equals(gatewayCode())) {
            throw exception(PAY_NEED_OPENID);
        }
        String key = "c" + p.tokenId() + ":" + idempotencyKey;
        return p.inStore(() -> {
            BillDO bill = billService.getBillBySession(p.sessionId());
            if (bill == null || !"SETTLING".equals(bill.getStatus())) {
                throw exception(PAY_BILL_NOT_SETTLING);
            }
            List<MoozuPayOrderDO> orders = moozuPayOrderService.listByBill(bill.getId());
            MoozuPayOrderDO same = orders.stream().filter(o -> key.equals(o.getIdempotencyKey())).findFirst().orElse(null);
            long due;
            if (same != null) {
                due = same.getAmount(); // 同一幂等键重放：返回同一张单
            } else {
                long paying = orders.stream().filter(o -> "PAYING".equals(o.getStatus()))
                        .mapToLong(MoozuPayOrderDO::getAmount).sum();
                due = nz(bill.getAmountDue()) - nz(bill.getPaidAmount()) - paying;
                if (due <= 0) {
                    throw exception(PAY_NOTHING_DUE);
                }
            }
            MoozuPayOrderService.JsapiOrder jo = moozuPayOrderService.createJsapi(bill.getId(), CHANNEL, due,
                    miniWxClient.appId(), StrUtil.blankToDefault(p.openId(), "mock-openid"), key);
            if (!bill.getId().equals(jo.order().getBillId())) {
                throw exception(PAY_IDEMPOTENCY_CONFLICT);
            }
            return prepayResult(jo);
        });
    }

    static PrepayResult prepayResult(MoozuPayOrderService.JsapiOrder jo) {
        PrepayResult r = new PrepayResult();
        r.setOrderNo(jo.order().getOrderNo());
        r.setAmount(jo.order().getAmount());
        r.setCurrency(jo.order().getCurrency());
        r.setStatus(jo.order().getStatus());
        r.setParams(jo.payParams());
        return r;
    }

    public OrderView get(RoomPrincipal p, String orderNo) {
        return p.inStore(() -> view(requireOwn(p, orderNo)));
    }

    /** 支付单须属于本会话的账单 */
    private MoozuPayOrderDO requireOwn(RoomPrincipal p, String orderNo) {
        BillDO bill = billService.getBillBySession(p.sessionId());
        MoozuPayOrderDO o;
        try {
            o = moozuPayOrderService.requireOrder(orderNo);
        } catch (RuntimeException e) {
            throw exception(PAY_ORDER_NOT_EXISTS);
        }
        if (bill == null || !bill.getId().equals(o.getBillId())) {
            throw exception(PAY_ORDER_NOT_EXISTS);
        }
        return o;
    }

    /**
     * 调试：模拟顾客付款成功（仅模拟通道）：模拟平台标记已付 → 生成签名回调 → 与真实回调同一入口处理。
     */
    public OrderView mockPaySuccess(RoomPrincipal p, String orderNo) {
        return p.inStore(() -> mockNotify(requireOwn(p, orderNo)));
    }

    /** 模拟平台标记已付 → 签名回调 → 与真实回调同一入口（门店上下文；仅模拟通道） */
    OrderView mockNotify(MoozuPayOrderDO o) {
        MockPayPlatform platform = appMockPayPlatformProvider.getIfAvailable();
        if (platform == null) {
            throw exception(PAY_NOTIFY_INVALID, "支付通道不是模拟通道");
        }
        MerchantCredential m = moozuPayMerchantService.resolveBySubMch(o.getChannel(), o.getStoreId(), o.getSubMchId());
        if (platform.markPaid(o.getChannel(), m.subMchId(), o.getOrderNo())) {
            String body = platform.notifyBody(o.getChannel(), m.subMchId(), o.getOrderNo());
            moozuPayOrderService.handleNotify(o.getChannel(),
                    Map.of(MockPayPlatform.SIGN_HEADER, MockPayPlatform.sign(m.secret(), body)), body);
        }
        return view(moozuPayOrderService.requireOrder(o.getOrderNo()));
    }

    static OrderView view(MoozuPayOrderDO o) {
        OrderView v = new OrderView();
        v.setOrderNo(o.getOrderNo());
        v.setAmount(o.getAmount());
        v.setCurrency(o.getCurrency());
        v.setStatus(o.getStatus());
        v.setApplyStatus(o.getApplyStatus());
        v.setApplied("APPLIED".equals(o.getApplyStatus()));
        v.setAutoRefundNo(o.getAutoRefundNo());
        return v;
    }

    private static long nz(Long v) {
        return v == null ? 0 : v;
    }

}
