package cn.iocoder.yudao.module.app.service;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.framework.store.core.util.StoreUtils;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.app.dal.dataobject.MiniPayOrderDO;
import cn.iocoder.yudao.module.app.dal.mysql.MiniPayOrderMapper;
import cn.iocoder.yudao.module.app.framework.MiniAppProperties;
import cn.iocoder.yudao.module.app.framework.MiniCodes;
import cn.iocoder.yudao.module.app.service.MiniTokenService.RoomPrincipal;
import cn.iocoder.yudao.module.app.wechat.MiniPayGateway;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillPaymentDO;
import cn.iocoder.yudao.module.trade.service.bill.BillService;
import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import jakarta.annotation.Resource;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.util.Map;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.app.enums.MiniAppErrorCodes.*;

/**
 * 小程序内付账单：
 * <ol>
 *     <li>店员先"开始结账"（规则引擎生成房费、确定应收），账单 SETTLING 后顾客才能付；金额 = 应收 − 已付（后端算，不收前端金额）</li>
 *     <li>下单：建支付单（幂等键）→ 支付通道 prepay → 返回 uni.requestPayment 参数</li>
 *     <li>回调：验签解密 → 支付单 CREATED → PAID（条件更新，重复回调只处理一次）→ BillService.pay(方法 WXPAY，幂等键 wxpay:&lt;商户单号&gt;)；
 *     写收款失败（如店员同时收了现金导致超付）记 apply_error，留待人工退款（进防飞单核对）</li>
 * </ol>
 * 支付通道是 {@link MiniPayGateway}（模拟 / 微信支付 v3），合并时主线接到 M 的统一支付通道。
 */
@Service
@Slf4j
public class MiniPayService {

    public static final String BILL_PAY_METHOD = BillService.PAY_WXPAY;

    @Resource
    private MiniPayOrderMapper miniPayOrderMapper;
    @Resource
    private MiniPayGateway miniPayGateway;
    @Resource
    private BillService billService;
    @Resource
    private MiniAppProperties miniAppProperties;
    @Resource
    private MiniTokenService miniTokenService;

    @Data
    public static class PrepayResult {
        private String outTradeNo;
        private long amount;
        private String currency;
        private MiniPayGateway.PayParams params;
    }

    @Data
    public static class OrderView {
        private String outTradeNo;
        private long amount;
        private String currency;
        private String status;
        private boolean applied;
        private String applyError;
    }

    public PrepayResult prepay(RoomPrincipal p, String idempotencyKey) {
        if (StrUtil.isBlank(p.openId()) && !"MOCK".equals(miniPayGateway.code())) {
            throw exception(PAY_NEED_OPENID);
        }
        String key = "c" + p.tokenId() + ":" + idempotencyKey;
        return p.inStore(() -> {
            MiniPayOrderDO existing = miniPayOrderMapper.selectByIdempotencyKey(key);
            if (existing != null) {
                return result(existing, gatewayParams(existing));
            }
            BillDO bill = billService.getBillBySession(p.sessionId());
            if (bill == null || !"SETTLING".equals(bill.getStatus())) {
                throw exception(PAY_BILL_NOT_SETTLING);
            }
            long due = (bill.getAmountDue() == null ? 0 : bill.getAmountDue()) - (bill.getPaidAmount() == null ? 0 : bill.getPaidAmount());
            if (due <= 0) {
                throw exception(PAY_NOTHING_DUE);
            }
            MiniPayOrderDO o = new MiniPayOrderDO();
            o.setId(IdWorker.getId());
            o.setOutTradeNo(MiniCodes.outTradeNo(p.storeId(), o.getId()));
            o.setSessionId(p.sessionId());
            o.setBillId(bill.getId());
            o.setRoomTokenId(p.tokenId());
            o.setMemberId(p.memberId());
            o.setOpenId(p.openId());
            o.setAmount(due);
            o.setCurrency(bill.getCurrency());
            o.setGateway(miniPayGateway.code());
            o.setStatus(MiniPayOrderDO.CREATED);
            o.setIdempotencyKey(key);
            try {
                miniPayOrderMapper.insert(o);
            } catch (DuplicateKeyException e) {
                MiniPayOrderDO winner = miniPayOrderMapper.selectByIdempotencyKey(key);
                if (winner == null) {
                    throw exception(PAY_IDEMPOTENCY_CONFLICT);
                }
                return result(winner, gatewayParams(winner));
            }
            MiniPayGateway.PayParams params = gatewayParams(o);
            miniPayOrderMapper.setPrepayId(o.getId(), params.prepayId());
            return result(o, params);
        });
    }

    private MiniPayGateway.PayParams gatewayParams(MiniPayOrderDO o) {
        String notify = StrUtil.blankToDefault(miniAppProperties.getWechat().getPay().getNotifyBaseUrl(), "")
                + "/app-api/wx-pay/notify/" + TenantContextHolder.getRequiredTenantId();
        return miniPayGateway.prepay(new MiniPayGateway.PrepayRequest(o.getOutTradeNo(), o.getAmount(), o.getCurrency(),
                "包房消费", o.getOpenId(), notify));
    }

    private static PrepayResult result(MiniPayOrderDO o, MiniPayGateway.PayParams params) {
        PrepayResult r = new PrepayResult();
        r.setOutTradeNo(o.getOutTradeNo());
        r.setAmount(o.getAmount());
        r.setCurrency(o.getCurrency());
        r.setParams(params);
        return r;
    }

    public OrderView get(RoomPrincipal p, String outTradeNo) {
        return p.inStore(() -> {
            MiniPayOrderDO o = miniPayOrderMapper.selectByOutTradeNo(outTradeNo);
            if (o == null || !o.getSessionId().equals(p.sessionId())) {
                throw exception(PAY_ORDER_NOT_EXISTS);
            }
            return view(o);
        });
    }

    /**
     * 支付结果回调（租户由回调地址给出，调用方已切到该租户）：验签解密 → 按商户单号里的门店切门店上下文 → 处理。
     * 返回处理后的支付单；重复回调幂等。
     */
    public OrderView handleNotify(Map<String, String> headers, String body) {
        MiniPayGateway.PayNotify n = miniPayGateway.parseNotify(headers, body);
        return applyNotify(n);
    }

    OrderView applyNotify(MiniPayGateway.PayNotify n) {
        Long storeId = MiniCodes.outTradeNoStore(n.outTradeNo());
        if (storeId == null) {
            throw exception(PAY_ORDER_NOT_EXISTS);
        }
        return StoreUtils.execute(storeId, () -> {
            MiniPayOrderDO o = miniPayOrderMapper.selectByOutTradeNo(n.outTradeNo());
            if (o == null) {
                throw exception(PAY_ORDER_NOT_EXISTS);
            }
            if (!n.success()) {
                return view(o);
            }
            if (n.amount() != o.getAmount()) {
                throw exception(PAY_AMOUNT_MISMATCH);
            }
            if (miniPayOrderMapper.markPaid(o.getId(), n.transactionId(), miniTokenService.nowUtc()) == 1
                    || (MiniPayOrderDO.PAID.equals(o.getStatus()) && o.getBillPaymentId() == null && o.getApplyError() == null)) {
                apply(o);
            }
            return view(miniPayOrderMapper.selectById(o.getId()));
        });
    }

    /** 写交易收款（幂等键固定，重放安全） */
    private void apply(MiniPayOrderDO o) {
        try {
            BillPaymentDO payment = billService.pay(o.getBillId(), BILL_PAY_METHOD, o.getAmount(), null,
                    "wxpay:" + o.getOutTradeNo());
            miniPayOrderMapper.setApplied(o.getId(), payment.getId(), null);
        } catch (ServiceException e) {
            log.error("[小程序支付] 已支付但写收款失败，需人工退款 outTradeNo={} bill={} amount={}", o.getOutTradeNo(),
                    o.getBillId(), o.getAmount(), e);
            miniPayOrderMapper.setApplied(o.getId(), null, StrUtil.maxLength(e.getMessage(), 250));
        }
    }

    private static OrderView view(MiniPayOrderDO o) {
        OrderView v = new OrderView();
        v.setOutTradeNo(o.getOutTradeNo());
        v.setAmount(o.getAmount());
        v.setCurrency(o.getCurrency());
        v.setStatus(o.getStatus());
        v.setApplied(o.getBillPaymentId() != null);
        v.setApplyError(o.getApplyError());
        return v;
    }

}
