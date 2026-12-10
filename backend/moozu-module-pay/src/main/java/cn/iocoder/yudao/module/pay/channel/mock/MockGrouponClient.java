package cn.iocoder.yudao.module.pay.channel.mock;

import cn.iocoder.yudao.module.pay.channel.MoozuChannelModels.*;
import cn.iocoder.yudao.module.pay.channel.MoozuGrouponClient;

import java.time.LocalDate;
import java.util.List;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.pay.enums.MoozuPayErrorCodes.GROUPON_PLATFORM_ERROR;

/** 模拟团购平台（美团 / 抖音各一个实例，见 {@link MockChannelConfiguration}）：行为委托给 {@link MockPayPlatform} */
public class MockGrouponClient implements MoozuGrouponClient {

    private final String platformCode;
    private final MockPayPlatform platform;

    public MockGrouponClient(String platformCode, MockPayPlatform platform) {
        this.platformCode = platformCode;
        this.platform = platform;
    }

    @Override
    public String platform() {
        return platformCode;
    }

    @Override
    public CouponInfo prepare(MerchantCredential merchant, String code) {
        return platform.prepare(platformCode, merchant.subMchId(), code);
    }

    @Override
    public RedeemResult redeem(MerchantCredential merchant, String code, String requestId, LocalDate businessDate) {
        return platform.redeem(platformCode, merchant.subMchId(), code, requestId, businessDate, false);
    }

    @Override
    public void cancel(MerchantCredential merchant, String code, String verifyId) {
        if (!platform.cancel(platformCode, merchant.subMchId(), code, verifyId)) {
            throw exception(GROUPON_PLATFORM_ERROR, "撤销失败：券码未核销或核销流水不符");
        }
    }

    @Override
    public List<StatementLine> statement(MerchantCredential merchant, LocalDate date) {
        return platform.grouponStatement(platformCode, merchant.subMchId(), date);
    }

}
