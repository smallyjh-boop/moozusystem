package cn.iocoder.yudao.module.pay.channel;

import cn.iocoder.yudao.module.pay.channel.MoozuChannelModels.*;

import java.time.LocalDate;
import java.util.List;

/**
 * 团购核销平台统一接口（美团、抖音）。真实实现接入前只有模拟实现 {@code MockMeituanGrouponClient} / {@code MockDouyinGrouponClient}。
 * 平台错误抛 ServiceException（GROUPON_PLATFORM_ERROR）。
 */
public interface MoozuGrouponClient {

    /** 平台编码：MEITUAN / DOUYIN */
    String platform();

    /** 券码校验（不核销） */
    CouponInfo prepare(MerchantCredential merchant, String code);

    /** 核销；requestId 幂等（同一 requestId 重试返回同一核销流水） */
    RedeemResult redeem(MerchantCredential merchant, String code, String requestId, LocalDate businessDate);

    /** 撤销核销（券恢复可用）；失败抛 GROUPON_PLATFORM_ERROR */
    void cancel(MerchantCredential merchant, String code, String verifyId);

    /** 平台日对账单（按核销营业日） */
    List<StatementLine> statement(MerchantCredential merchant, LocalDate date);

}
