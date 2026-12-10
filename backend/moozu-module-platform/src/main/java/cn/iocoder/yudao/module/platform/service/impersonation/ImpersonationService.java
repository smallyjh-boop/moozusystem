package cn.iocoder.yudao.module.platform.service.impersonation;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.common.biz.system.oauth2.OAuth2TokenCommonApi;
import cn.iocoder.yudao.framework.common.biz.system.oauth2.dto.OAuth2AccessTokenCreateReqDTO;
import cn.iocoder.yudao.framework.common.biz.system.oauth2.dto.OAuth2AccessTokenRespDTO;
import cn.iocoder.yudao.framework.common.enums.UserTypeEnum;
import cn.iocoder.yudao.framework.datapermission.core.util.DataPermissionUtils;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.framework.tenant.core.util.TenantUtils;
import cn.iocoder.yudao.module.infra.api.config.ConfigApi;
import cn.iocoder.yudao.module.platform.controller.admin.vo.ImpersonationCreateReqVO;
import cn.iocoder.yudao.module.platform.dal.dataobject.ImpersonationAuditDO;
import cn.iocoder.yudao.module.platform.dal.dataobject.ImpersonationDO;
import cn.iocoder.yudao.module.platform.dal.mysql.ImpersonationAuditMapper;
import cn.iocoder.yudao.module.platform.dal.mysql.ImpersonationMapper;
import cn.iocoder.yudao.module.platform.framework.PlatformClock;
import cn.iocoder.yudao.module.platform.framework.PlatformProperties;
import cn.iocoder.yudao.module.platform.service.billing.BrandDirectory;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import jakarta.annotation.Resource;
import lombok.Data;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;

import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserId;
import static cn.iocoder.yudao.framework.security.core.util.SecurityFrameworkUtils.getLoginUserNickname;
import static cn.iocoder.yudao.module.platform.enums.PlatformErrorCodes.*;

/**
 * 代登录排障：平台客服申请"以某品牌身份登录" → 品牌管理员授权 或 平台主管审批（二选一，芋道参数配置
 * moozu.platform.impersonation.approval-mode，申请时定下）→ 申请人开始，签发受限令牌（限时，默认 30 分钟）
 * → 守卫拦截：手机号脱敏、资金类写接口拒绝、全程审计（审计对该品牌可见）。
 *
 * 受限令牌：以品牌管理员账号（system_tenant.contact_user_id）签发普通访问令牌，scope 带 moozu-impersonation:&lt;申请编号&gt;，
 * 由 {@code ImpersonationGuardInterceptor} 识别；申请结束或过期后该 scope 的令牌（含刷新出的新令牌）一律拒绝。
 */
@Slf4j
@Service
public class ImpersonationService {

    public static final String SCOPE_PREFIX = "moozu-impersonation:";
    public static final String MODE_BRAND_ADMIN = "BRAND_ADMIN";
    public static final String MODE_PLATFORM_SUPERVISOR = "PLATFORM_SUPERVISOR";
    public static final String CONFIG_KEY_APPROVAL_MODE = "moozu.platform.impersonation.approval-mode";

    public static final String PENDING = "PENDING";
    public static final String APPROVED = "APPROVED";
    public static final String REJECTED = "REJECTED";
    public static final String ACTIVE = "ACTIVE";
    public static final String ENDED = "ENDED";
    public static final String EXPIRED = "EXPIRED";

    @Resource
    private ImpersonationMapper impersonationMapper;
    @Resource
    private ImpersonationAuditMapper auditMapper;
    @Resource
    private BrandDirectory brandDirectory;
    @Resource
    private OAuth2TokenCommonApi oauth2TokenApi;
    @Resource
    private ConfigApi configApi;
    @Resource
    private PlatformProperties platformProperties;
    @Resource
    private PlatformClock platformClock;

    @Data
    public static class StartResult {
        private Long impersonationId;
        private Long brandTenantId;
        private Long targetUserId;
        private String accessToken;
        private LocalDateTime expiresAtUtc;
    }

    /** 当前生效的授权方式：参数配置优先，其次 moozu.platform.impersonation.approval-mode */
    public String currentApprovalMode() {
        String mode = null;
        try {
            mode = configApi.getConfigValueByKey(CONFIG_KEY_APPROVAL_MODE);
        } catch (RuntimeException e) {
            log.warn("[currentApprovalMode][读取参数配置失败，使用默认值]", e);
        }
        mode = StrUtil.blankToDefault(StrUtil.trim(mode), platformProperties.getImpersonation().getApprovalMode());
        return MODE_PLATFORM_SUPERVISOR.equalsIgnoreCase(mode) ? MODE_PLATFORM_SUPERVISOR : MODE_BRAND_ADMIN;
    }

    /** 平台客服申请 */
    public ImpersonationDO request(ImpersonationCreateReqVO reqVO) {
        BrandDirectory.Brand brand = brandDirectory.get(reqVO.getBrandTenantId());
        if (brand == null || Objects.equals(brand.id(), platformProperties.getPlatformTenantId())) {
            throw exception(BRAND_NOT_EXISTS);
        }
        if (brand.contactUserId() == null) {
            throw exception(IMPERSONATION_TARGET_INVALID);
        }
        int minutes = reqVO.getDurationMinutes() != null ? reqVO.getDurationMinutes()
                : platformProperties.getImpersonation().getDefaultDurationMinutes();
        minutes = Math.min(minutes, platformProperties.getImpersonation().getMaxDurationMinutes());
        ImpersonationDO imp = new ImpersonationDO();
        imp.setBrandTenantId(brand.id());
        imp.setRequesterUserId(getLoginUserId());
        imp.setRequesterName(StrUtil.blankToDefault(getLoginUserNickname(), String.valueOf(getLoginUserId())));
        imp.setReason(reqVO.getReason());
        imp.setApprovalMode(currentApprovalMode());
        imp.setStatus(PENDING);
        imp.setDurationMinutes(minutes);
        imp.setMaskMobile(true);
        imp.setTargetUserId(brand.contactUserId());
        impersonationMapper.insert(imp);
        return imp;
    }

    /** 品牌管理员授权（当前租户必须是被代登录的品牌） */
    public ImpersonationDO approveByBrand(Long id, boolean approve) {
        ImpersonationDO imp = validate(id);
        if (!Objects.equals(imp.getBrandTenantId(), TenantContextHolder.getTenantId())) {
            throw exception(IMPERSONATION_NOT_EXISTS);
        }
        if (!MODE_BRAND_ADMIN.equals(imp.getApprovalMode())) {
            throw exception(IMPERSONATION_APPROVER_INVALID, "平台主管");
        }
        return decide(imp, approve);
    }

    /** 平台主管审批（不能审批自己的申请） */
    public ImpersonationDO approveByPlatform(Long id, boolean approve) {
        ImpersonationDO imp = validate(id);
        if (!MODE_PLATFORM_SUPERVISOR.equals(imp.getApprovalMode())) {
            throw exception(IMPERSONATION_APPROVER_INVALID, "品牌管理员");
        }
        if (Objects.equals(imp.getRequesterUserId(), getLoginUserId())) {
            throw exception(IMPERSONATION_SELF_APPROVE);
        }
        return decide(imp, approve);
    }

    private ImpersonationDO decide(ImpersonationDO imp, boolean approve) {
        int rows = impersonationMapper.update(null, Wrappers.<ImpersonationDO>lambdaUpdate()
                .eq(ImpersonationDO::getId, imp.getId()).eq(ImpersonationDO::getStatus, PENDING)
                .set(ImpersonationDO::getStatus, approve ? APPROVED : REJECTED)
                .set(ImpersonationDO::getApproverUserId, getLoginUserId())
                .set(ImpersonationDO::getApproverTenantId, TenantContextHolder.getTenantId())
                .set(ImpersonationDO::getApprovedAtUtc, platformClock.nowUtc()));
        if (rows != 1) {
            throw exception(IMPERSONATION_STATUS_INVALID, imp.getStatus());
        }
        return impersonationMapper.selectById(imp.getId());
    }

    /** 申请人开始代登录：签发受限令牌（在品牌租户中、以品牌管理员身份），限时 */
    public StartResult start(Long id) {
        ImpersonationDO imp = validate(id);
        if (!Objects.equals(imp.getRequesterUserId(), getLoginUserId())) {
            throw exception(IMPERSONATION_NOT_EXISTS);
        }
        LocalDateTime now = platformClock.nowUtc();
        LocalDateTime expires = now.plusMinutes(imp.getDurationMinutes());
        int rows = impersonationMapper.update(null, Wrappers.<ImpersonationDO>lambdaUpdate()
                .eq(ImpersonationDO::getId, id).eq(ImpersonationDO::getStatus, APPROVED)
                .set(ImpersonationDO::getStatus, ACTIVE)
                .set(ImpersonationDO::getStartedAtUtc, now)
                .set(ImpersonationDO::getExpiresAtUtc, expires));
        if (rows != 1) {
            throw exception(IMPERSONATION_STATUS_INVALID, imp.getStatus());
        }
        OAuth2AccessTokenCreateReqDTO dto = new OAuth2AccessTokenCreateReqDTO();
        dto.setUserId(imp.getTargetUserId());
        dto.setUserType(UserTypeEnum.ADMIN.getValue());
        dto.setClientId(platformProperties.getImpersonation().getClientId());
        dto.setScopes(List.of(SCOPE_PREFIX + id));
        // 在品牌租户中签发；签发时读取被代登录账号的昵称，不能套用平台客服自己的数据权限（部门范围）
        OAuth2AccessTokenRespDTO token = TenantUtils.execute(imp.getBrandTenantId(),
                () -> DataPermissionUtils.executeIgnore(() -> oauth2TokenApi.createAccessToken(dto)));
        StartResult r = new StartResult();
        r.setImpersonationId(id);
        r.setBrandTenantId(imp.getBrandTenantId());
        r.setTargetUserId(imp.getTargetUserId());
        r.setAccessToken(token.getAccessToken());
        r.setExpiresAtUtc(expires);
        return r;
    }

    /** 申请人提前结束 */
    public ImpersonationDO end(Long id) {
        ImpersonationDO imp = validate(id);
        if (!Objects.equals(imp.getRequesterUserId(), getLoginUserId())) {
            throw exception(IMPERSONATION_NOT_EXISTS);
        }
        finish(imp, ENDED, "申请人结束");
        return impersonationMapper.selectById(id);
    }

    /** 结束 / 过期（条件更新：只从 ACTIVE 或 APPROVED 转） */
    public void finish(ImpersonationDO imp, String status, String reason) {
        impersonationMapper.update(null, Wrappers.<ImpersonationDO>lambdaUpdate()
                .eq(ImpersonationDO::getId, imp.getId()).in(ImpersonationDO::getStatus, ACTIVE, APPROVED)
                .set(ImpersonationDO::getStatus, status)
                .set(ImpersonationDO::getEndedAtUtc, platformClock.nowUtc())
                .set(ImpersonationDO::getEndReason, reason));
    }

    public ImpersonationDO validate(Long id) {
        ImpersonationDO imp = id == null ? null : impersonationMapper.selectById(id);
        if (imp == null) {
            throw exception(IMPERSONATION_NOT_EXISTS);
        }
        return imp;
    }

    public ImpersonationDO get(Long id) {
        return impersonationMapper.selectById(id);
    }

    /** 平台侧：全部（或某品牌）申请 */
    public List<ImpersonationDO> getList(Long brandTenantId) {
        return impersonationMapper.selectListByBrand(brandTenantId);
    }

    /** 品牌侧：针对本品牌的申请（显式按当前租户过滤） */
    public List<ImpersonationDO> getListForCurrentBrand() {
        return impersonationMapper.selectListByBrand(TenantContextHolder.getRequiredTenantId());
    }

    /** 品牌侧：本品牌的代登录审计（品牌级表，租户拦截器 + 行级安全只返回本品牌） */
    public List<ImpersonationAuditDO> getAuditListForCurrentBrand(Long impersonationId) {
        return auditMapper.selectListBySession(impersonationId);
    }

    /** 写审计（在被代登录品牌的上下文中） */
    public void audit(ImpersonationDO imp, String method, String path, String query, Long storeId, Integer resultCode,
                      boolean denied, String denyReason, String ip) {
        ImpersonationAuditDO a = new ImpersonationAuditDO();
        a.setImpersonationId(imp.getId());
        a.setOperatorUserId(imp.getRequesterUserId());
        a.setOperatorName(imp.getRequesterName());
        a.setTargetUserId(imp.getTargetUserId());
        a.setHttpMethod(method);
        a.setPath(StrUtil.maxLength(path, 250));
        a.setQueryString(StrUtil.maxLength(query, 500));
        a.setOccurredStoreId(storeId);
        a.setResultCode(resultCode);
        a.setDenied(denied);
        a.setDenyReason(StrUtil.maxLength(denyReason, 120));
        a.setClientIp(ip);
        a.setOccurredAtUtc(platformClock.nowUtc());
        TenantUtils.execute(imp.getBrandTenantId(), () -> {
            auditMapper.insert(a);
        });
    }

}
