package cn.iocoder.yudao.module.app.service;

import cn.iocoder.yudao.module.app.dal.dataobject.MiniMessageDO;
import cn.iocoder.yudao.module.app.dal.dataobject.MiniPayOrderDO;
import cn.iocoder.yudao.module.app.dal.mysql.MiniPayOrderMapper;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillDO;
import cn.iocoder.yudao.module.trade.service.bill.BillService;
import jakarta.annotation.Resource;
import lombok.Data;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.app.enums.MiniAppErrorCodes.PAY_BILL_NOT_SETTLING;

/** 管理后台的小程序功能（门店上下文由 store-id 头给出） */
@Service
public class MiniAdminService {

    @Resource
    private MiniMessageService miniMessageService;
    @Resource
    private MiniPayOrderMapper miniPayOrderMapper;
    @Resource
    private BillService billService;
    @Resource
    private cn.iocoder.yudao.module.app.framework.MiniAppProperties miniAppProperties;

    /** 推送"账单待付"：账单须在结账中；同一账单同一应收金额对同一顾客只发一次 */
    public List<MiniMessageDO> notifyBillDue(Long sessionId) {
        BillDO bill = billService.getBillBySession(sessionId);
        if (bill == null || !"SETTLING".equals(bill.getStatus())) {
            throw exception(PAY_BILL_NOT_SETTLING);
        }
        long due = bill.getAmountDue() - (bill.getPaidAmount() == null ? 0 : bill.getPaidAmount());
        Map<String, String> data = new LinkedHashMap<>();
        data.put("amount1", String.format("%.2f", due / 100.0));
        data.put("thing2", "请在小程序内查看账单并支付");
        return miniMessageService.sendToSession(sessionId, MiniMessageService.BILL_DUE,
                miniAppProperties.getWechat().getEntryPage() + "?to=bill", data, "bill:" + bill.getId() + ":" + bill.getAmountDue());
    }

    public List<MiniMessageDO> messages(String openId, String templateKey) {
        return miniMessageService.recent(openId, templateKey);
    }

    @Data
    public static class PayOrderAdminView {
        private Long id;
        private String outTradeNo;
        private Long billId;
        private Long amount;
        private String currency;
        private String gateway;
        private String status;
        private String transactionId;
        private LocalDateTime paidAtUtc;
        private Long billPaymentId;
        private String applyError;
    }

    public List<PayOrderAdminView> payOrders(Long sessionId) {
        return miniPayOrderMapper.selectListBySession(sessionId).stream().map(MiniAdminService::view).toList();
    }

    private static PayOrderAdminView view(MiniPayOrderDO o) {
        PayOrderAdminView v = new PayOrderAdminView();
        v.setId(o.getId());
        v.setOutTradeNo(o.getOutTradeNo());
        v.setBillId(o.getBillId());
        v.setAmount(o.getAmount());
        v.setCurrency(o.getCurrency());
        v.setGateway(o.getGateway());
        v.setStatus(o.getStatus());
        v.setTransactionId(o.getTransactionId());
        v.setPaidAtUtc(o.getPaidAtUtc());
        v.setBillPaymentId(o.getBillPaymentId());
        v.setApplyError(o.getApplyError());
        return v;
    }

}
