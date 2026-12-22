package cn.iocoder.yudao.module.pay.service;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.module.pay.channel.MoozuChannelModels.*;
import cn.iocoder.yudao.module.pay.channel.MoozuGrouponClient;
import cn.iocoder.yudao.module.pay.dal.dataobject.MoozuPayGrouponDO;
import cn.iocoder.yudao.module.pay.dal.dataobject.MoozuPayRefundDO;
import cn.iocoder.yudao.module.pay.dal.mysql.MoozuPayGrouponMapper;
import cn.iocoder.yudao.module.pay.framework.MoozuPayMethods;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillDO;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillPaymentDO;
import cn.iocoder.yudao.module.trade.service.bill.BillService;
import cn.iocoder.yudao.module.trade.enums.TradeErrorCodes;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.util.List;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.pay.enums.MoozuPayErrorCodes.*;

/**
 * 团购核销：券码校验 → 本地登记 REDEEMING（同一券码在品牌内唯一索引兜底，并发核销同一券只成功一次）→ 平台核销（requestId 幂等）→
 * 作为收款方式写入账单（GROUPON_MT / GROUPON_DY，幂等键 groupon:<记录编号>）→ REDEEMED。
 * 账单无法入账（超付、已取消结账）时立即撤销平台核销，记录 FAILED。撤销 = 走退款（整张），见 {@link MoozuPayRefundService}。
 */
@Slf4j
@Service
public class MoozuGrouponService {

    @Resource
    private MoozuPayGrouponMapper moozuPayGrouponMapper;
    @Resource
    private MoozuPayMerchantService moozuPayMerchantService;
    @Resource
    private MoozuPayChannelRegistry moozuPayChannelRegistry;
    @Resource
    private MoozuPayRefundService moozuPayRefundService;
    @Resource
    private cn.iocoder.yudao.module.pay.dal.mysql.MoozuPayRefundMapper moozuPayRefundMapper;
    @Resource
    private MoozuPayStoreContext moozuPayStoreContext;
    @Resource
    private BillService billService;

    /** 券码校验（不核销） */
    public CouponInfo prepare(String platform, String code) {
        MoozuGrouponClient client = client(platform);
        MerchantCredential merchant = moozuPayMerchantService.resolve(platform, moozuPayStoreContext.storeId());
        return client.prepare(merchant, code);
    }

    public MoozuPayGrouponDO redeem(Long billId, String platform, String code, String idempotencyKey) {
        MoozuPayGrouponDO existing = moozuPayGrouponMapper.selectByIdempotencyKey(idempotencyKey);
        if (existing != null) {
            return sameRequest(existing, billId, platform, code);
        }
        MoozuGrouponClient client = client(platform);
        BillDO bill = billService.getBill(billId);
        if (bill == null || !"SETTLING".equals(bill.getStatus())) {
            throw exception(PAY_BILL_NOT_SETTLING);
        }
        long remaining = bill.getAmountDue() - bill.getPaidAmount();
        MerchantCredential merchant = moozuPayMerchantService.resolve(platform, moozuPayStoreContext.storeId());
        CouponInfo info = client.prepare(merchant, code);
        if (!"VALID".equals(info.status())) {
            throw exception(GROUPON_COUPON_INVALID, info.status());
        }
        if (info.amount() > remaining) {
            throw exception(GROUPON_AMOUNT_EXCEEDS, info.amount(), remaining);
        }
        MoozuPayGrouponDO g = new MoozuPayGrouponDO();
        g.setPlatform(platform);
        g.setCouponCode(code);
        g.setBillId(billId);
        g.setDealId(info.dealId());
        g.setDealName(info.dealName());
        g.setAmount(info.amount());
        g.setStatus("REDEEMING");
        g.setSubMchId(merchant.subMchId());
        g.setBusinessDate(moozuPayStoreContext.businessDate());
        g.setOperatorUserId(moozuPayStoreContext.operatorId());
        g.setIdempotencyKey(idempotencyKey);
        g.setCreatedAtUtc(moozuPayStoreContext.nowUtc());
        try {
            moozuPayGrouponMapper.insert(g);
        } catch (DuplicateKeyException e) {
            MoozuPayGrouponDO winner = moozuPayGrouponMapper.selectByIdempotencyKey(idempotencyKey);
            if (winner != null) {
                return sameRequest(winner, billId, platform, code);
            }
            throw exception(GROUPON_CODE_IN_USE);
        }
        RedeemResult r;
        try {
            r = client.redeem(merchant, code, String.valueOf(g.getId()), g.getBusinessDate());
        } catch (RuntimeException e) {
            // 平台超时：不知道是否已核销，保持 REDEEMING，由补单用同一 requestId 重试（平台幂等）
            log.warn("[groupon] 核销调用异常，待补单 id={}", g.getId(), e);
            throw exception(GROUPON_PLATFORM_ERROR, "核销结果未知，请稍后在补单中确认");
        }
        if (!r.success()) {
            moozuPayGrouponMapper.markFailed(g.getId(), StrUtil.maxLength(r.failReason(), 250));
            throw exception(GROUPON_COUPON_INVALID, r.failReason());
        }
        moozuPayGrouponMapper.markVerified(g.getId(), r.verifyId(), moozuPayStoreContext.nowUtc());
        g.setPlatformVerifyId(r.verifyId());
        apply(g, merchant);
        return moozuPayGrouponMapper.selectById(g.getId());
    }

    /** 入账；账单无法入账则撤销平台核销 */
    private void apply(MoozuPayGrouponDO g, MerchantCredential merchant) {
        String operator = g.getOperatorUserId() == null ? null : String.valueOf(g.getOperatorUserId());
        BillPaymentDO payment;
        try {
            payment = billService.payExternal(g.getBillId(), MoozuPayMethods.grouponMethod(g.getPlatform()),
                    g.getAmount(), operator, "groupon:" + g.getId());
        } catch (ServiceException e) {
            client(g.getPlatform()).cancel(merchant, g.getCouponCode(), g.getPlatformVerifyId());
            moozuPayGrouponMapper.markFailed(g.getId(), StrUtil.maxLength("账单无法入账，已撤销核销：" + e.getMessage(), 250));
            throw exception(GROUPON_APPLY_FAILED, e.getMessage());
        }
        moozuPayGrouponMapper.markRedeemed(g.getId(), payment.getId());
    }

    /** 补单：REDEEMING 的记录用同一 requestId 重试核销（平台幂等）并入账 */
    public int syncPending() {
        int n = 0;
        for (MoozuPayGrouponDO g : moozuPayGrouponMapper.selectList(MoozuPayGrouponDO::getStatus, "REDEEMING")) {
            try {
                MerchantCredential merchant = moozuPayMerchantService.resolveBySubMch(g.getPlatform(), g.getStoreId(),
                        g.getSubMchId());
                if (g.getPlatformVerifyId() == null) {
                    RedeemResult r = client(g.getPlatform()).redeem(merchant, g.getCouponCode(), String.valueOf(g.getId()),
                            g.getBusinessDate());
                    if (!r.success()) {
                        moozuPayGrouponMapper.markFailed(g.getId(), StrUtil.maxLength(r.failReason(), 250));
                        continue;
                    }
                    moozuPayGrouponMapper.markVerified(g.getId(), r.verifyId(), moozuPayStoreContext.nowUtc());
                    g.setPlatformVerifyId(r.verifyId());
                }
                apply(g, merchant);
                n++;
            } catch (RuntimeException e) {
                log.warn("[groupon] 补单失败 id={}", g.getId(), e);
            }
        }
        return n;
    }

    /** 撤销核销（整张）：走退款流程（权限、原因、审计、可退额度），平台撤销成功后记录 REVOKED */
    public MoozuPayRefundDO revoke(Long grouponId, String reason, String idempotencyKey) {
        MoozuPayGrouponDO g = moozuPayGrouponMapper.selectById(grouponId);
        if (g == null) {
            throw exception(GROUPON_NOT_EXISTS);
        }
        if (!"REDEEMED".equals(g.getStatus()) || g.getBillPaymentId() == null) {
            MoozuPayRefundDO done = moozuPayRefundMapper.selectByIdempotencyKey(idempotencyKey);
            if (done != null) {
                return done; // 重放
            }
            throw exception(GROUPON_NOT_REVOCABLE);
        }
        return moozuPayRefundService.refundPayment(g.getBillId(), g.getBillPaymentId(), g.getAmount(), reason,
                idempotencyKey);
    }

    /** 本店按营业日分页（可选状态、平台） */
    public cn.iocoder.yudao.framework.common.pojo.PageResult<MoozuPayGrouponDO> page(java.time.LocalDate businessDate,
            String status, String platform, cn.iocoder.yudao.framework.common.pojo.PageParam page) {
        return moozuPayGrouponMapper.selectPageByBusinessDate(page, businessDate, status, platform);
    }

    public List<MoozuPayGrouponDO> listByBill(Long billId) {
        return moozuPayGrouponMapper.selectListByBillId(billId);
    }

    private MoozuGrouponClient client(String platform) {
        if (!MoozuPayMethods.GROUPON_PLATFORMS.contains(platform)) {
            throw exception(GROUPON_PLATFORM_INVALID, platform);
        }
        return moozuPayChannelRegistry.grouponClient(platform);
    }

    /** 幂等重放必须是同一张账单、同一平台、同一券码 */
    private static MoozuPayGrouponDO sameRequest(MoozuPayGrouponDO found, Long billId, String platform, String code) {
        if (!found.getBillId().equals(billId) || !found.getPlatform().equals(platform) || !found.getCouponCode().equals(code)) {
            throw exception(TradeErrorCodes.IDEMPOTENCY_CONFLICT);
        }
        return found;
    }

}
