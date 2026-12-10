package cn.iocoder.yudao.module.roomsvc.service;

import cn.iocoder.yudao.module.trade.dal.dataobject.BillDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillPaymentDO;
import cn.iocoder.yudao.module.trade.service.bill.ExternalPaymentMethod;
import jakarta.annotation.Resource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Lazy;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.roomsvc.enums.SvcErrorCodes.CORP_PAYLOAD_INVALID;

/**
 * 本模块向交易模块注册的扩展收款方式（{@link ExternalPaymentMethod}）：
 * <ul>
 *     <li>CORPORATE_CREDIT 企业挂账：单位额度条件原子扣减 + 挂账记录（按收款编号唯一）</li>
 *     <li>RSV_DEPOSIT 预订定金抵扣：定金 PAID → APPLIED（只能一次）</li>
 * </ul>
 * 都在交易模块的收款事务内执行，失败则整笔收款回滚。
 */
@Configuration(proxyBeanMethods = false)
public class SvcPaymentMethods {

    @Bean
    public ExternalPaymentMethod svcCorporateCreditPaymentMethod(@Lazy CorpCreditService corpCreditService) {
        return new ExternalPaymentMethod() {
            @Override
            public String method() {
                return CorpCreditService.PAY_METHOD_CORPORATE_CREDIT;
            }

            @Override
            public void onPay(BillDO bill, BillPaymentDO payment, Object payload) {
                if (!(payload instanceof CorpCreditService.ChargePayload p)) {
                    throw exception(CORP_PAYLOAD_INVALID);
                }
                corpCreditService.onCharge(bill, payment, p);
            }
        };
    }

    @Bean
    public ExternalPaymentMethod svcReservationDepositPaymentMethod(@Lazy ReservationService reservationService) {
        return new ExternalPaymentMethod() {
            @Override
            public String method() {
                return ReservationService.PAY_METHOD_DEPOSIT;
            }

            @Override
            public void onPay(BillDO bill, BillPaymentDO payment, Object payload) {
                if (!(payload instanceof Long reservationId)) {
                    throw exception(CORP_PAYLOAD_INVALID);
                }
                reservationService.onApplyDeposit(bill, payment, reservationId);
            }
        };
    }

}
