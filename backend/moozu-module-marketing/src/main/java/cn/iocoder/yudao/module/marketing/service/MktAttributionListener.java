package cn.iocoder.yudao.module.marketing.service;

import cn.iocoder.yudao.module.marketing.dal.dataobject.MktTouchDO;
import cn.iocoder.yudao.module.marketing.dal.mysql.MktTouchMapper;
import cn.iocoder.yudao.module.marketing.framework.MarketingConfigKeys;
import cn.iocoder.yudao.module.store.service.config.MoozuConfigService;
import cn.iocoder.yudao.module.trade.service.bill.BillPaidListener;
import jakarta.annotation.Resource;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * 效果归因（账单结清扩展点，结账同一事务）：会员在归因窗口（marketing.attributionDays）内被触达过，
 * 则把这张账单记到最近一次尚未转化的触达上（到店 + 带来消费）。每条触达只转化一次（条件更新）。
 */
@Component
@Order(20)
public class MktAttributionListener implements BillPaidListener {

    @Resource
    private MktTouchMapper mktTouchMapper;
    @Resource
    private MoozuConfigService moozuConfigService;

    @Override
    public void onBillPaid(Event e) {
        if (e.memberId() == null) {
            return;
        }
        int days = moozuConfigService.getInt(MarketingConfigKeys.ATTRIBUTION_DAYS);
        List<MktTouchDO> touches = mktTouchMapper.selectAttributable(e.memberId(), e.paidAtUtc().minusDays(days), e.paidAtUtc());
        if (!touches.isEmpty()) {
            mktTouchMapper.convert(touches.get(0).getId(), e.billId(), e.storeId(), e.amountDue(), e.paidAtUtc());
        }
    }

}
