package cn.iocoder.yudao.module.audit.service.auth;

import cn.iocoder.yudao.module.audit.dal.dataobject.SensitiveOpLogDO;
import cn.iocoder.yudao.module.audit.dal.mysql.SensitiveOpLogMapper;
import cn.iocoder.yudao.module.audit.service.AuditClock;
import cn.iocoder.yudao.module.trade.service.TradeOrigin;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 敏感操作审计写入：
 * 放行的记录与业务同一事务（业务回滚则审计也回滚，授权码也不消耗）；被拒的记录用独立事务（REQUIRES_NEW），
 * 业务事务回滚后仍保留"谁在什么时候试图做什么被拒"。
 */
@Slf4j
@Component
public class SensitiveOpLogWriter {

    @Resource
    private SensitiveOpLogMapper sensitiveOpLogMapper;
    @Resource
    private AuditClock auditClock;
    @Resource
    private PlatformTransactionManager transactionManager;

    /** 一次敏感操作的上下文 */
    public record OpContext(String opType, long amount, Long sessionId, Long billId, String refType, Long refId,
                            String itemType, String itemName, Long operatorUserId, String reason) {
    }

    public SensitiveOpLogDO allowed(OpContext ctx, String method, Long authorizer, Long grantId) {
        SensitiveOpLogDO log = build(ctx);
        log.setAuthMethod(method);
        log.setAuthorizerUserId(authorizer);
        log.setGrantId(grantId);
        log.setResult(SensitiveOpLogDO.ALLOWED);
        sensitiveOpLogMapper.insert(log);
        return log;
    }

    public void denied(OpContext ctx, String method, Long grantId, Integer denyCode, String denyReason) {
        SensitiveOpLogDO row = build(ctx);
        row.setAuthMethod(method);
        row.setGrantId(grantId);
        row.setResult(SensitiveOpLogDO.DENIED);
        row.setDenyCode(denyCode);
        row.setDenyReason(denyReason == null ? null : denyReason.length() > 255 ? denyReason.substring(0, 255) : denyReason);
        try {
            TransactionTemplate tx = new TransactionTemplate(transactionManager);
            tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            tx.executeWithoutResult(s -> sensitiveOpLogMapper.insert(row));
        } catch (RuntimeException e) {
            // 审计写失败不能掩盖原本的"拒绝"
            log.warn("[audit] 写入被拒敏感操作审计失败：{}", e.getMessage());
        }
    }

    private SensitiveOpLogDO build(OpContext ctx) {
        SensitiveOpLogDO row = new SensitiveOpLogDO();
        row.setBusinessDate(auditClock.businessDate());
        row.setOccurredAtUtc(auditClock.nowUtc());
        row.setOpType(ctx.opType());
        row.setAmount(ctx.amount());
        row.setSessionId(ctx.sessionId());
        row.setBillId(ctx.billId());
        row.setRefType(ctx.refType());
        row.setRefId(ctx.refId());
        row.setItemType(ctx.itemType());
        row.setItemName(ctx.itemName() == null ? null : ctx.itemName().length() > 128 ? ctx.itemName().substring(0, 128) : ctx.itemName());
        row.setOperatorUserId(ctx.operatorUserId());
        row.setReason(ctx.reason() == null ? null : ctx.reason().length() > 255 ? ctx.reason().substring(0, 255) : ctx.reason());
        row.setOrigin(TradeOrigin.get());
        return row;
    }

}
