package cn.iocoder.yudao.module.app.service;

import cn.iocoder.yudao.module.trade.service.guard.StoreLeaseWriteGuard;
import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.module.app.framework.MiniAppConfigKeys;
import cn.iocoder.yudao.module.app.service.MiniTokenService.RoomPrincipal;
import cn.iocoder.yudao.module.clock.dal.dataobject.ClockExtensionDO;
import cn.iocoder.yudao.module.clock.dal.dataobject.ClockOrderDO;
import cn.iocoder.yudao.module.clock.service.ClockOrderService;
import cn.iocoder.yudao.module.roomsvc.service.SvcOrderService;
import cn.iocoder.yudao.module.store.service.config.MoozuConfigService;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillDO;
import cn.iocoder.yudao.module.trade.enums.TradeErrorCodes;
import cn.iocoder.yudao.module.trade.service.bill.BillService;
import jakarta.annotation.Resource;
import lombok.Data;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.stream.Collectors;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.app.enums.MiniAppErrorCodes.*;

/**
 * 顾客自助结账（E4，配置 trade.selfCheckout.enabled，默认关）：顾客在小程序账单页自己"开始结账"，
 * 之后与店员开始结账完全相同——由 {@link BillService#startSettle} 按同一套计价生成房费、折扣、低消补足并冻结应收，
 * 顾客再用已有的小程序支付（/app-api/wx-pay/prepay，收银统一支付单）付款。
 * <ul>
 *     <li>拒绝：有待确认的加钟、进行中的钟（已派 / 上钟中）、未出品的点单（出品单 PENDING / PRINTED）</li>
 *     <li>互斥：与店员开始结账 / 派钟 / 下钟 / 点单共用账单头行锁（lockForSettle 条件更新 OPEN → SETTLING）；
 *     钟在锁内由钟房 SessionCloseGuard 复查，点单在同一事务锁后复查（锁前已提交的点单都能看到，锁后的点单写账会失败）</li>
 *     <li>幂等：账单已是 SETTLING（顾客重复点、店员已先开始结账、并发请求的后到者）直接返回当前应收，不重复计价</li>
 * </ul>
 * 未付款前店员仍可"取消结账"回到消费中（交易原有逻辑）。
 */
@Service
public class CustomerSelfCheckoutService {

    @Resource
    private org.springframework.beans.factory.ObjectProvider<StoreLeaseWriteGuard> appLeaseWriteGuards;
    @Resource
    private BillService billService;
    @Resource
    private ClockOrderService clockOrderService;
    @Resource
    private SvcOrderService svcOrderService;
    @Resource
    private MoozuConfigService configService;
    @Resource
    private CustomerQueryService customerQueryService;
    @Resource
    private TransactionTemplate transactionTemplate;

    @Data
    public static class Result {
        /** true = 本次请求开始了结账；false = 账单已在结账中（幂等返回） */
        private boolean started;
        /** 待付 = 应收 − 已付（不含支付中的支付单） */
        private long toPay;
        private CustomerQueryService.MyBill bill;
    }

    /** 门店是否开启自助结账（顾客端决定是否显示按钮） */
    public boolean enabled(RoomPrincipal p) {
        return p.inStore(() -> configService.getBool(MiniAppConfigKeys.SELF_CHECKOUT_ENABLED));
    }

    public Result selfCheckout(RoomPrincipal p) {
        return p.inStore(() -> {
            if (!configService.getBool(MiniAppConfigKeys.SELF_CHECKOUT_ENABLED)) {
                throw exception(SELF_CHECKOUT_DISABLED);
            }
            // 门店网关断网接管期间，顾客直连云端的写入一律拒绝（与扫码点单、确认加钟同一规则）
            StoreLeaseWriteGuard guard = appLeaseWriteGuards == null ? null : appLeaseWriteGuards.getIfAvailable();
            if (guard != null) {
                guard.checkCustomerWrite();
            }
            BillDO bill = billService.getBillBySession(p.sessionId());
            if (bill == null) {
                throw exception(ROOM_TOKEN_INVALID);
            }
            if (!"OPEN".equals(bill.getStatus())) {
                return result(p, false);
            }
            List<Long> sessionIds = billService.getSessionGroup(p.sessionId());
            precheck(sessionIds);
            try {
                transactionTemplate.executeWithoutResult(status -> {
                    // 账单头行锁 + OPEN → SETTLING；同事务内钟房守卫复查未下钟的钟
                    billService.startSettle(p.sessionId());
                    // 锁后复查点单：锁前已提交的点单都可见；锁后的点单写账单明细时会因账单不是 OPEN 失败
                    long undelivered = svcOrderService.countUndeliveredTickets(sessionIds);
                    if (undelivered > 0) {
                        throw exception(SELF_CHECKOUT_ORDER_UNDELIVERED, undelivered);
                    }
                });
            } catch (ServiceException e) {
                if (!TradeErrorCodes.BILL_NOT_OPEN.getCode().equals(e.getCode())) {
                    throw e;
                }
                // 与店员 / 另一部手机同时开始结账：后到者看到的是已在结账中，幂等返回
                return result(p, false);
            }
            return result(p, true);
        });
    }

    /** 锁前的友好检查（给出具体原因）；最终以锁内复查为准 */
    private void precheck(List<Long> sessionIds) {
        List<ClockOrderDO> active = sessionIds.stream()
                .flatMap(id -> clockOrderService.listBySession(id).stream())
                .filter(o -> ClockOrderDO.ACTIVE.contains(o.getStatus()))
                .distinct().toList();
        for (ClockOrderDO o : active) {
            if (clockOrderService.listExtensions(o.getId()).stream()
                    .anyMatch(x -> ClockExtensionDO.PENDING.equals(x.getStatus()))) {
                throw exception(SELF_CHECKOUT_EXTENSION_PENDING);
            }
        }
        if (!active.isEmpty()) {
            throw exception(SELF_CHECKOUT_CLOCK_ACTIVE, active.stream().map(ClockOrderDO::getItemName)
                    .distinct().collect(Collectors.joining("、")));
        }
        long undelivered = svcOrderService.countUndeliveredTickets(sessionIds);
        if (undelivered > 0) {
            throw exception(SELF_CHECKOUT_ORDER_UNDELIVERED, undelivered);
        }
    }

    private Result result(RoomPrincipal p, boolean started) {
        CustomerQueryService.MyBill b = customerQueryService.myBill(p);
        if (!"SETTLING".equals(b.getStatus()) && !"PAID".equals(b.getStatus())) {
            throw exception(SELF_CHECKOUT_BILL_CLOSED);
        }
        Result r = new Result();
        r.setStarted(started);
        r.setBill(b);
        r.setToPay(Math.max(0, (b.getAmountDue() == null ? 0 : b.getAmountDue()) - b.getPaidAmount()));
        return r;
    }

}
