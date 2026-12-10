package cn.iocoder.yudao.module.audit.service.auth;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.common.biz.system.permission.PermissionCommonApi;
import cn.iocoder.yudao.framework.common.exception.ServiceException;
import cn.iocoder.yudao.module.audit.dal.dataobject.SensitiveOpLogDO;
import cn.iocoder.yudao.module.audit.framework.AuditConfigKeys;
import cn.iocoder.yudao.module.audit.service.auth.SensitiveOpLogWriter.OpContext;
import cn.iocoder.yudao.module.store.service.config.MoozuConfigService;
import cn.iocoder.yudao.module.trade.dal.dataobject.BillItemDO;
import cn.iocoder.yudao.module.trade.dal.mysql.BillItemMapper;
import cn.iocoder.yudao.module.trade.service.TradeOrigin;
import cn.iocoder.yudao.module.trade.service.bill.BillService;
import cn.iocoder.yudao.module.trade.service.guard.SensitiveOperationGuard;
import jakarta.annotation.Resource;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.util.List;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;
import static cn.iocoder.yudao.module.audit.enums.AuditErrorCodes.AUTH_REQUIRED;

/**
 * 交易扩展点 {@link SensitiveOperationGuard} 的实现：经理授权 + 敏感操作审计。
 *
 * 判定（阈值是配置项，品牌 / 门店可改）：
 * <ul>
 *     <li>负数调整（手工折扣）：抵掉整张账单 → 免单 FREE_BILL（总要授权）；超过 audit.auth.discountFreeLimit → DISCOUNT</li>
 *     <li>单价为 0 的商品 / 服务 → 赠送 GIFT（audit.auth.giftRequiresAuth）</li>
 *     <li>冲销金额超过 audit.auth.voidFreeLimit → VOID_ITEM</li>
 *     <li>越权类（误开台超时取消、超时退钟、改价）：业务方已判定需要授权</li>
 * </ul>
 * 授权方式：操作人本人有 audit:auth:grant（越权类为业务方的越权权限）且 audit.auth.selfGrantAllowed=true（默认）→ SELF；
 * 请求头 X-Moozu-Auth-Code（经理授权码）→ CODE；请求头 X-Moozu-Auth-Grant（远程审批单号）→ REMOTE。
 * 网关离线重放（TradeOrigin = GATEWAY_OFFLINE）或没有登录用户（系统内部调用）不拦截，记 UNVERIFIED 进防飞单日报。
 */
@Component
public class AuditSensitiveOperationGuard implements SensitiveOperationGuard {

    public static final String HEADER_CODE = "X-Moozu-Auth-Code";
    public static final String HEADER_GRANT = "X-Moozu-Auth-Grant";

    @Resource
    private AuditAuthService auditAuthService;
    @Resource
    private SensitiveOpLogWriter sensitiveOpLogWriter;
    @Resource
    private MoozuConfigService moozuConfigService;
    @Resource
    private PermissionCommonApi permissionCommonApi;
    @Resource
    private BillItemMapper auditBillItemMapper;

    /** 明细变更分类结果；null = 不是敏感操作 */
    record Classified(OpType op, long amount, String refType, Long refId) {
    }

    /**
     * 分类（纯函数）：
     *
     * @param billNet 账单当前净额（变更前所有明细合计）
     */
    static Classified classify(ItemChange c, long billNet, long discountFreeLimit, long voidFreeLimit, boolean giftRequiresAuth) {
        if (c.voiding()) {
            long amount = Math.abs(c.amount());
            return amount > voidFreeLimit ? new Classified(OpType.VOID_ITEM, amount, "ITEM", c.voidedItemId()) : null;
        }
        if (BillService.TYPE_ADJUST.equals(c.itemType()) && c.amount() < 0) {
            long discount = -c.amount();
            if (billNet > 0 && discount >= billNet) {
                return new Classified(OpType.FREE_BILL, discount, "SESSION", c.sessionId());
            }
            return discount > discountFreeLimit ? new Classified(OpType.DISCOUNT, discount, "SESSION", c.sessionId()) : null;
        }
        if ((BillService.TYPE_PRODUCT.equals(c.itemType()) || BillService.TYPE_SERVICE.equals(c.itemType()))
                && c.unitPrice() == 0 && giftRequiresAuth) {
            return new Classified(OpType.GIFT, 0, "SESSION", c.sessionId());
        }
        return null;
    }

    @Override
    public void beforeItemChange(ItemChange change) {
        long billNet = 0;
        if (!change.voiding() && BillService.TYPE_ADJUST.equals(change.itemType()) && change.amount() < 0) {
            billNet = auditBillItemMapper.selectListByBillIds(List.of(change.billId())).stream()
                    .mapToLong(BillItemDO::getAmount).sum();
        }
        Classified c = classify(change, billNet,
                moozuConfigService.getLong(AuditConfigKeys.DISCOUNT_FREE_LIMIT),
                moozuConfigService.getLong(AuditConfigKeys.VOID_FREE_LIMIT),
                moozuConfigService.getBool(AuditConfigKeys.GIFT_REQUIRES_AUTH));
        if (c == null) {
            return;
        }
        Long user = getLoginUserId();
        OpContext ctx = new OpContext(c.op().name(), c.amount(), change.sessionId(), change.billId(), c.refType(), c.refId(),
                change.itemType(), change.name(), user, null);
        if (unverified(user)) {
            sensitiveOpLogWriter.allowed(ctx, SensitiveOpLogDO.METHOD_UNVERIFIED, null, null);
            return;
        }
        boolean selfAllowed = selfGrantAllowed();
        if (selfAllowed && permissionCommonApi.hasAnyPermissions(user, AuditAuthService.PERMISSION_GRANT)) {
            sensitiveOpLogWriter.allowed(ctx, SensitiveOpLogDO.METHOD_SELF, user, null);
            return;
        }
        AuditAuthService.Credential credential = credential();
        if (credential == null) {
            ServiceException e = exception(AUTH_REQUIRED, AuthCodes.label(c.op()), c.amount());
            sensitiveOpLogWriter.denied(ctx, SensitiveOpLogDO.METHOD_NONE, null, e.getCode(), e.getMessage());
            throw e;
        }
        consume(ctx, credential, c.op(), c.amount(), c.refType(), c.refId(), user, !selfAllowed);
    }

    /** 配置 audit.auth.selfGrantAllowed：有授权权限的人自己操作是否算本人授权（默认 true） */
    private boolean selfGrantAllowed() {
        return moozuConfigService.getBool(AuditConfigKeys.SELF_GRANT_ALLOWED);
    }

    @Override
    public Long authorizeOverride(OverrideRequest r) {
        OpContext ctx = new OpContext(r.opType().name(), r.amount(), r.sessionId(), r.billId(), r.refType(), r.refId(),
                null, null, r.operatorUserId(), r.reason());
        boolean selfAllowed = selfGrantAllowed();
        if (r.operatorHasPermission() && selfAllowed) {
            sensitiveOpLogWriter.allowed(ctx, SensitiveOpLogDO.METHOD_SELF, r.operatorUserId(), null);
            return r.operatorUserId();
        }
        if (r.operatorUserId() == null || TradeOrigin.GATEWAY_OFFLINE.equals(TradeOrigin.get())) {
            if (r.operatorUserId() != null) {
                sensitiveOpLogWriter.allowed(ctx, SensitiveOpLogDO.METHOD_UNVERIFIED, null, null);
            }
            return r.operatorUserId();
        }
        AuditAuthService.Credential credential = credential();
        if (credential == null) {
            sensitiveOpLogWriter.denied(ctx, SensitiveOpLogDO.METHOD_NONE, null, null, "无越权权限且未提供授权");
            return null;
        }
        return consume(ctx, credential, r.opType(), r.amount(), r.refType(), r.refId(), r.operatorUserId(), !selfAllowed);
    }

    @Override
    public boolean hasCredential() {
        return credential() != null;
    }

    private Long consume(OpContext ctx, AuditAuthService.Credential credential, OpType op, long amount, String refType,
                         Long refId, Long user, boolean forbidSelfIssued) {
        try {
            AuditAuthService.Consumed used = forbidSelfIssued
                    ? auditAuthService.consume(credential, op, amount, refType, refId, user, true)
                    : auditAuthService.consume(credential, op, amount, refType, refId, user);
            sensitiveOpLogWriter.allowed(ctx, AuthGrantTypes.method(used.grantType()), used.authorizerUserId(), used.grantId());
            return used.authorizerUserId();
        } catch (ServiceException e) {
            sensitiveOpLogWriter.denied(ctx, credential.code() != null ? SensitiveOpLogDO.METHOD_CODE : SensitiveOpLogDO.METHOD_REMOTE,
                    credential.grantId(), e.getCode(), e.getMessage());
            throw e;
        }
    }

    private static boolean unverified(Long user) {
        return user == null || TradeOrigin.GATEWAY_OFFLINE.equals(TradeOrigin.get());
    }

    /** 当前 HTTP 请求携带的授权凭证；没有请求或没有凭证返回 null */
    static AuditAuthService.Credential credential() {
        RequestAttributes attrs = RequestContextHolder.getRequestAttributes();
        if (!(attrs instanceof ServletRequestAttributes sra)) {
            return null;
        }
        HttpServletRequest request = sra.getRequest();
        String code = StrUtil.trimToNull(request.getHeader(HEADER_CODE));
        String grant = StrUtil.trimToNull(request.getHeader(HEADER_GRANT));
        Long grantId = null;
        if (grant != null) {
            try {
                grantId = Long.parseLong(grant);
            } catch (NumberFormatException e) {
                grantId = -1L;
            }
        }
        AuditAuthService.Credential c = new AuditAuthService.Credential(code, code != null ? null : grantId);
        return c.present() ? c : null;
    }

    /** 授权单类型 → 审计里的授权方式 */
    static final class AuthGrantTypes {
        private AuthGrantTypes() {
        }

        static String method(String grantType) {
            return cn.iocoder.yudao.module.audit.dal.dataobject.AuthGrantDO.TYPE_REMOTE.equals(grantType)
                    ? SensitiveOpLogDO.METHOD_REMOTE : SensitiveOpLogDO.METHOD_CODE;
        }
    }

}
