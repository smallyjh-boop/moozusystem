package cn.iocoder.yudao.module.audit.service.auth;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.audit.dal.dataobject.AuthGrantDO;
import cn.iocoder.yudao.module.audit.dal.mysql.AuthGrantMapper;
import cn.iocoder.yudao.module.audit.framework.AuditConfigKeys;
import cn.iocoder.yudao.module.audit.framework.AuditProperties;
import cn.iocoder.yudao.module.audit.service.AuditClock;
import cn.iocoder.yudao.module.store.service.config.MoozuConfigService;
import cn.iocoder.yudao.module.trade.service.guard.SensitiveOperationGuard.OpType;
import jakarta.annotation.Resource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Set;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.module.audit.enums.AuditErrorCodes.*;

/**
 * 经理授权（门店级）：
 * <ul>
 *     <li>授权码：经理手机端生成（权限 audit:auth:grant），绑定操作类型、金额上限，可选绑定单据；短时有效；只能用一次；
 *     明文只在生成时返回一次，库里只存 HMAC 摘要</li>
 *     <li>远程审批：店员发起申请（操作类型、金额、单据、原因）→ 经理在手机上批准 / 拒绝 → 申请人本人重试操作时带上审批单号，
 *     只能用一次</li>
 * </ul>
 * 使用（{@link #consume}）必须在业务事务内调用：条件更新 status → USED 与业务写入同一事务，业务失败则授权不消耗；
 * 并发使用同一授权码只有一个成功。
 */
@Service
public class AuditAuthService {

    /** 有此权限的人：可生成授权码、审批，自己做敏感操作时无需授权码（本人授权，仍写审计） */
    public static final String PERMISSION_GRANT = "audit:auth:grant";

    private static final int MAX_CODE_RETRY = 5;

    @Resource
    private AuthGrantMapper authGrantMapper;
    @Resource
    private MoozuConfigService moozuConfigService;
    @Resource
    private AuditClock auditClock;
    @Resource
    private AuditProperties auditProperties;
    @Resource
    private AuthAttemptLimiter authAttemptLimiter;

    /** 请求携带的授权凭证 */
    public record Credential(String code, Long grantId) {
        public boolean present() {
            return StrUtil.isNotBlank(code) || grantId != null;
        }
    }

    /** 使用结果 */
    public record Consumed(Long grantId, String grantType, Long authorizerUserId) {
    }

    public record GeneratedCode(Long grantId, String code, String opTypes, long maxAmount, LocalDateTime expiresAtUtc) {
    }

    // ==================== 授权码 ====================

    public GeneratedCode generateCode(Collection<OpType> ops, long maxAmount, Integer ttlMinutes, String refType,
                                      Long refId, String note, Long issuerUserId) {
        if (ops == null || ops.isEmpty()) {
            throw exception(AUTH_OP_TYPE_INVALID, "空");
        }
        int defaultTtl = moozuConfigService.getInt(AuditConfigKeys.CODE_TTL_MINUTES);
        int ttl = ttlMinutes == null ? defaultTtl : ttlMinutes;
        if (ttl < 1 || ttl > 60) {
            throw exception(AUTH_TTL_INVALID, 60);
        }
        LocalDateTime now = auditClock.nowUtc();
        expireStale();
        for (int attempt = 0; attempt < MAX_CODE_RETRY; attempt++) {
            String code = AuthCodes.newCode(auditProperties.getCodeDigits());
            AuthGrantDO grant = new AuthGrantDO();
            grant.setGrantType(AuthGrantDO.TYPE_CODE);
            grant.setOpTypes(AuthCodes.join(ops));
            grant.setMaxAmount(Math.max(0, maxAmount));
            grant.setCodeDigest(digest(code));
            grant.setStatus(AuthGrantDO.ACTIVE);
            grant.setIssuerUserId(issuerUserId);
            grant.setRefType(StrUtil.trimToNull(refType));
            grant.setRefId(refId);
            grant.setNote(StrUtil.trimToNull(note));
            grant.setBusinessDate(auditClock.businessDate());
            grant.setCreatedAtUtc(now);
            grant.setExpiresAtUtc(now.plusMinutes(ttl));
            try {
                authGrantMapper.insert(grant);
                return new GeneratedCode(grant.getId(), code, grant.getOpTypes(), grant.getMaxAmount(), grant.getExpiresAtUtc());
            } catch (DuplicateKeyException e) {
                // 与本店历史授权码摘要撞了：换一个
            }
        }
        throw exception(AUTH_CODE_CONFLICT);
    }

    public void revoke(Long id) {
        if (authGrantMapper.revoke(id) != 1) {
            throw exception(AUTH_GRANT_NOT_EXISTS);
        }
    }

    // ==================== 远程审批 ====================

    public AuthGrantDO requestRemote(OpType op, long amount, String refType, Long refId, String reason, Long requester) {
        int ttl = moozuConfigService.getInt(AuditConfigKeys.REMOTE_TTL_MINUTES);
        LocalDateTime now = auditClock.nowUtc();
        AuthGrantDO grant = new AuthGrantDO();
        grant.setGrantType(AuthGrantDO.TYPE_REMOTE);
        grant.setOpTypes(op.name());
        grant.setMaxAmount(Math.max(0, amount));
        grant.setRequestedAmount(Math.max(0, amount));
        grant.setStatus(AuthGrantDO.PENDING);
        grant.setRequesterUserId(requester);
        grant.setRefType(StrUtil.trimToNull(refType));
        grant.setRefId(refId);
        grant.setReason(StrUtil.trimToNull(reason));
        grant.setBusinessDate(auditClock.businessDate());
        grant.setCreatedAtUtc(now);
        grant.setExpiresAtUtc(now.plusMinutes(ttl));
        authGrantMapper.insert(grant);
        return grant;
    }

    /**
     * 审批：批准后申请人在有效期内重试操作即可（只能用一次）；可下调金额上限。不能审批自己的申请。
     */
    public AuthGrantDO decide(Long id, boolean approve, Long maxAmount, String note, Long approver) {
        AuthGrantDO grant = authGrantMapper.selectById(id);
        if (grant == null || !AuthGrantDO.TYPE_REMOTE.equals(grant.getGrantType())) {
            throw exception(AUTH_GRANT_NOT_EXISTS);
        }
        if (Objects.equals(grant.getRequesterUserId(), approver)) {
            throw exception(AUTH_SELF_APPROVE);
        }
        LocalDateTime now = auditClock.nowUtc();
        int ttl = moozuConfigService.getInt(AuditConfigKeys.REMOTE_TTL_MINUTES);
        long limit = maxAmount != null ? Math.max(0, Math.min(maxAmount, grant.getMaxAmount())) : grant.getMaxAmount();
        int n = authGrantMapper.decide(id, approve ? AuthGrantDO.APPROVED : AuthGrantDO.REJECTED, approver, now,
                approve ? now.plusMinutes(ttl) : grant.getExpiresAtUtc(), limit, StrUtil.trimToNull(note));
        if (n != 1) {
            AuthGrantDO latest = authGrantMapper.selectById(id);
            String status = latest.getStatus();
            if (AuthGrantDO.PENDING.equals(status) && !latest.getExpiresAtUtc().isAfter(now)) {
                status = AuthGrantDO.EXPIRED;
            }
            throw exception(AUTH_GRANT_NOT_PENDING, status);
        }
        return authGrantMapper.selectById(id);
    }

    public AuthGrantDO get(Long id) {
        return authGrantMapper.selectById(id);
    }

    public List<AuthGrantDO> listPending() {
        expireStale();
        return authGrantMapper.selectListByStatus(AuthGrantDO.TYPE_REMOTE, AuthGrantDO.PENDING);
    }

    public List<AuthGrantDO> listByBusinessDate(java.time.LocalDate businessDate) {
        expireStale();
        return authGrantMapper.selectListByBusinessDate(businessDate);
    }

    // ==================== 使用 ====================

    /**
     * 消费授权（必须在业务事务内调用）。
     *
     * @throws cn.iocoder.yudao.framework.common.exception.ServiceException 凭证无效
     */
    public Consumed consume(Credential credential, OpType op, long amount, String refType, Long refId, Long userId) {
        return consume(credential, op, amount, refType, refId, userId, false);
    }

    /**
     * @param forbidSelfIssued true 时拒绝操作人自己生成的授权码（配置 audit.auth.selfGrantAllowed=false：必须另一个人授权）；
     *                         远程审批本来就不能审批自己的申请
     */
    public Consumed consume(Credential credential, OpType op, long amount, String refType, Long refId, Long userId,
                            boolean forbidSelfIssued) {
        LocalDateTime now = auditClock.nowUtc();
        Long tenantId = TenantContextHolder.getRequiredTenantId();
        if (StrUtil.isNotBlank(credential.code())) {
            if (authAttemptLimiter.isLocked(tenantId, userId)) {
                throw exception(AUTH_LOCKED);
            }
            AuthGrantDO grant = authGrantMapper.selectByDigest(digest(credential.code()));
            if (grant == null || !AuthGrantDO.TYPE_CODE.equals(grant.getGrantType())
                    || AuthGrantDO.REVOKED.equals(grant.getStatus())) {
                authAttemptLimiter.recordFailure(tenantId, userId);
                throw exception(AUTH_CODE_INVALID);
            }
            if (AuthGrantDO.USED.equals(grant.getStatus())) {
                throw exception(AUTH_CODE_USED);
            }
            if (forbidSelfIssued && Objects.equals(grant.getIssuerUserId(), userId)) {
                throw exception(AUTH_SELF_CODE);
            }
            validate(grant, op, amount, refType, refId, now);
            if (authGrantMapper.consume(grant.getId(), AuthGrantDO.ACTIVE, now, userId, op.name(), amount, refType, refId) != 1) {
                throw exception(AUTH_CODE_USED);
            }
            return new Consumed(grant.getId(), AuthGrantDO.TYPE_CODE, grant.getIssuerUserId());
        }
        AuthGrantDO grant = authGrantMapper.selectById(credential.grantId());
        if (grant == null || !AuthGrantDO.TYPE_REMOTE.equals(grant.getGrantType())) {
            throw exception(AUTH_GRANT_NOT_EXISTS);
        }
        if (!Objects.equals(grant.getRequesterUserId(), userId)) {
            throw exception(AUTH_GRANT_NOT_REQUESTER);
        }
        if (!AuthGrantDO.APPROVED.equals(grant.getStatus())) {
            throw exception(AUTH_GRANT_NOT_APPROVED, grant.getStatus());
        }
        validate(grant, op, amount, refType, refId, now);
        if (authGrantMapper.consume(grant.getId(), AuthGrantDO.APPROVED, now, userId, op.name(), amount, refType, refId) != 1) {
            throw exception(AUTH_GRANT_NOT_APPROVED, AuthGrantDO.USED);
        }
        return new Consumed(grant.getId(), AuthGrantDO.TYPE_REMOTE, grant.getIssuerUserId());
    }

    static void validate(AuthGrantDO grant, OpType op, long amount, String refType, Long refId, LocalDateTime now) {
        if (AuthGrantDO.EXPIRED.equals(grant.getStatus()) || !grant.getExpiresAtUtc().isAfter(now)) {
            throw exception(AUTH_CODE_EXPIRED);
        }
        Set<OpType> allowed = AuthCodes.parse(grant.getOpTypes());
        if (!allowed.contains(op)) {
            throw exception(AUTH_OP_NOT_ALLOWED, op.name(), grant.getOpTypes());
        }
        if (amount > grant.getMaxAmount()) {
            throw exception(AUTH_AMOUNT_EXCEEDED, amount, grant.getMaxAmount());
        }
        if (grant.getRefId() != null && (!grant.getRefId().equals(refId)
                || (grant.getRefType() != null && !grant.getRefType().equals(refType)))) {
            throw exception(AUTH_REF_MISMATCH);
        }
    }

    private String digest(String code) {
        return AuthCodes.digest(auditProperties.getCodePepper(), TenantContextHolder.getRequiredTenantId(),
                StoreContextHolder.getRequiredStoreId(), code);
    }

    private void expireStale() {
        authGrantMapper.expireStale(auditClock.nowUtc());
    }

}
