package cn.iocoder.yudao.module.device.service;

import cn.hutool.core.util.StrUtil;
import cn.iocoder.yudao.framework.common.enums.CommonStatusEnum;
import cn.iocoder.yudao.framework.common.enums.UserTypeEnum;
import cn.iocoder.yudao.framework.security.core.LoginUser;
import cn.iocoder.yudao.framework.store.core.context.StoreContextHolder;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.clock.dal.dataobject.TechnicianDO;
import cn.iocoder.yudao.module.clock.dal.mysql.TechnicianMapper;
import cn.iocoder.yudao.framework.common.util.servlet.ServletUtils;
import cn.iocoder.yudao.module.device.framework.SameSite;
import cn.iocoder.yudao.module.device.dal.dataobject.DeviceDO;
import cn.iocoder.yudao.module.device.dal.mysql.DeviceMapper;
import cn.iocoder.yudao.module.device.enums.DeviceType;
import cn.iocoder.yudao.module.device.framework.DeviceCrypto;
import cn.iocoder.yudao.module.device.framework.DeviceProperties;
import cn.iocoder.yudao.module.device.framework.GuestBaseUrls;
import cn.iocoder.yudao.module.device.framework.StaffOfflinePassCrypto;
import cn.iocoder.yudao.module.platform.framework.ImpersonationGuardInterceptor;
import cn.iocoder.yudao.module.store.dal.dataobject.StoreStaffDO;
import cn.iocoder.yudao.module.store.dal.mysql.StoreStaffMapper;
import cn.iocoder.yudao.module.system.api.permission.PermissionApi;
import cn.iocoder.yudao.module.system.api.user.AdminUserApi;
import cn.iocoder.yudao.module.system.api.user.dto.AdminUserRespDTO;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Service;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 员工断网凭证签发（H2）：员工在线时由后台 / 技师端静默获取并定期续签，门店断网时凭它在店内网关的员工页操作。
 * 门店级：调用方在门店上下文内（{@code @StoreRequired} 已校验该员工能访问本门店、任职有效）。
 *
 * <p>只给登录人自己签、只签当前门店；凭证里的权限 = 签发那一刻云端的真实权限，一个都没有就不签。
 * 停用的账号、代登录、跨租户访问不签。门店没有网关、网关没上报店内地址（或不是私网地址）、云端没配设备主密钥时返回 null，
 * 前端就不启用断网切换。
 */
@Service
public class GatewayStaffPassService {

    /** 凭证权限代码（与 gateway/internal/staffpass 一致）→ 云端权限标识 */
    static final Map<String, String> PERMISSIONS = new LinkedHashMap<>();
    static final String PERM_TECH = "tech";

    static {
        PERMISSIONS.put("open", "trade:session:operate");
        PERMISSIONS.put("view", "trade:session:query");
        PERMISSIONS.put("settle", "trade:bill:settle");
        PERMISSIONS.put("order", "service:order:place");
        PERMISSIONS.put("callq", "service:call:query");
        PERMISSIONS.put("call", "service:call:operate");
        PERMISSIONS.put("board", "clock:board:query");
        PERMISSIONS.put("clock", "clock:order:operate");
        PERMISSIONS.put("ext", "clock:extension:request");
        PERMISSIONS.put("work", "clock:rotation:manage");
        PERMISSIONS.put(PERM_TECH, "clock:tech:self");
    }

    private static final Pattern ORIGIN = Pattern.compile("^(https?)://([A-Za-z0-9.-]{1,100})(:\\d{1,5})?$");

    @Resource
    private DeviceMapper deviceMapper;
    @Resource
    private DeviceProperties deviceProperties;
    @Resource
    private PermissionApi permissionApi;
    @Resource
    private AdminUserApi adminUserApi;
    @Resource
    private TechnicianMapper staffPassTechnicianMapper;
    @Resource
    private StoreStaffMapper staffPassStoreStaffMapper;

    /**
     * @param pass       凭证（每个请求带，明文传输）
     * @param key        本人 key：只用来签名，不能发给网关、不能写日志
     * @param gatewayUrl 签凭证那台网关的店内地址（私网）
     * @param onSite     员工设备与网关同一外网出口（人在店里）：只有这时前端才自动跳到店内页，店外只给按钮
     */
    public record Issued(String pass, String key, String gatewayUrl, long issuedAtMs, long expiresAtMs, String name,
                         List<String> perms, Long technicianId, boolean onSite) {
    }

    /**
     * @param user         登录用户
     * @param returnOrigin 当前页面来源（网络恢复后网关页只会返回这个来源）；不合法按没有处理
     * @param nowMs        当前时间（UTC 毫秒）
     */
    public Issued issue(LoginUser user, String returnOrigin, long nowMs) {
        if (user == null || StrUtil.isBlank(deviceProperties.getMasterKey())
                || !Objects.equals(user.getUserType(), UserTypeEnum.ADMIN.getValue())
                || ImpersonationGuardInterceptor.impersonationId(user) != null
                || (user.getVisitTenantId() != null && !Objects.equals(user.getVisitTenantId(), user.getTenantId()))) {
            return null;
        }
        DeviceDO gateway = GatewayGuestPassService.pickGateway(deviceMapper.selectActiveByType(DeviceType.GATEWAY.name()));
        String url = gateway == null ? null : GuestBaseUrls.normalize(gateway.getGuestBaseUrl());
        if (url == null) {
            return null;
        }
        // 登录令牌在账号停用后可能还没过期：以账号当前状态为准
        AdminUserRespDTO account = adminUserApi.getUser(user.getId());
        if (account == null || !CommonStatusEnum.ENABLE.getStatus().equals(account.getStatus())) {
            return null;
        }
        long technicianId = 0;
        List<String> perms = new ArrayList<>();
        for (Map.Entry<String, String> e : PERMISSIONS.entrySet()) {
            if (!permissionApi.hasAnyPermissions(user.getId(), e.getValue())) {
                continue;
            }
            if (PERM_TECH.equals(e.getKey())) {
                TechnicianDO tech = staffPassTechnicianMapper.selectByUserId(user.getId());
                if (tech == null || !CommonStatusEnum.ENABLE.getStatus().equals(tech.getStatus())) {
                    continue;
                }
                technicianId = tech.getId();
            }
            perms.add(e.getKey());
        }
        if (perms.isEmpty()) {
            return null;
        }
        long exp = nowMs + Math.max(1, deviceProperties.getStaffPassTtlMinutes()) * 60_000L;
        // 借调等有截止时间的任职：凭证不超过任职截止
        StoreStaffDO staff = staffPassStoreStaffMapper.selectByUserId(user.getId());
        if (staff != null && staff.getValidTo() != null) {
            exp = Math.min(exp, staff.getValidTo().atZone(ZoneId.systemDefault()).toInstant().toEpochMilli());
        }
        Long tenantId = TenantContextHolder.getRequiredTenantId();
        Long storeId = StoreContextHolder.getRequiredStoreId();
        String name = StrUtil.maxLength(StrUtil.blankToDefault(account.getNickname(), account.getUsername()), 20);
        String secret = DeviceCrypto.deriveSecret(deviceProperties.getMasterKey(), tenantId, storeId, gateway.getDeviceCode(),
                gateway.getSecretVersion());
        String pass = StaffOfflinePassCrypto.sign(secret, new StaffOfflinePassCrypto.Pass(tenantId, storeId,
                gateway.getDeviceCode(), user.getId(), technicianId, perms, nowMs, exp, name, normalizeOrigin(returnOrigin)));
        return new Issued(pass, StaffOfflinePassCrypto.key(secret, pass), url, nowMs, exp, name, perms,
                technicianId == 0 ? null : technicianId, SameSite.same(gateway.getEgressIp(), ServletUtils.getClientIP()));
    }

    /** 返回来源：https 任意主机；http 只允许本机与私网地址（店内部署 / 开发）；其余返回空串 */
    static String normalizeOrigin(String raw) {
        if (raw == null) {
            return "";
        }
        Matcher m = ORIGIN.matcher(raw.trim());
        if (!m.matches()) {
            return "";
        }
        String host = m.group(2);
        if ("http".equals(m.group(1)) && !"localhost".equals(host) && !host.startsWith("127.") && !GuestBaseUrls.isPrivateIpv4(host)) {
            return "";
        }
        return raw.trim().toLowerCase();
    }

}
