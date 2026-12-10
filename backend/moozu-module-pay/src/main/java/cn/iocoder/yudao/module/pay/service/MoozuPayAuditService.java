package cn.iocoder.yudao.module.pay.service;

import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.module.pay.dal.dataobject.MoozuPayAuditDO;
import cn.iocoder.yudao.module.pay.dal.mysql.MoozuPayAuditMapper;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Service;

import java.util.List;

/** 收银资金审计（品牌级，只追加）：退款、撤销核销、现金差额 / 修正、商户配置变更、无法入账自动退款 */
@Service
public class MoozuPayAuditService {

    public static final String REFUND = "REFUND";
    public static final String GROUPON_REVOKE = "GROUPON_REVOKE";
    public static final String CASH_DIFF = "CASH_DIFF";
    public static final String CASH_ADJUST = "CASH_ADJUST";
    public static final String MERCHANT_UPDATE = "MERCHANT_UPDATE";
    public static final String AUTO_REFUND = "AUTO_REFUND";

    @Resource
    private MoozuPayAuditMapper moozuPayAuditMapper;
    @Resource
    private MoozuPayStoreContext moozuPayStoreContext;

    public MoozuPayAuditDO record(String action, String refType, Long refId, Long amount, String reason,
                                  Object before, Object after, Long operatorUserId) {
        MoozuPayAuditDO a = new MoozuPayAuditDO();
        a.setOccurredStoreId(StoreContextHolder.getStoreId());
        a.setAction(action);
        a.setRefType(refType);
        a.setRefId(refId);
        a.setAmount(amount);
        a.setReason(reason);
        a.setBeforeJson(before == null ? null : JsonUtils.toJsonString(before));
        a.setAfterJson(after == null ? null : JsonUtils.toJsonString(after));
        a.setOperatorUserId(operatorUserId);
        a.setCreatedAtUtc(moozuPayStoreContext.nowUtc());
        moozuPayAuditMapper.insert(a);
        return a;
    }

    public List<MoozuPayAuditDO> list(Long storeId, String action) {
        List<MoozuPayAuditDO> all = moozuPayAuditMapper.selectListByStore(storeId, action);
        return all.size() > 500 ? all.subList(0, 500) : all;
    }

}
