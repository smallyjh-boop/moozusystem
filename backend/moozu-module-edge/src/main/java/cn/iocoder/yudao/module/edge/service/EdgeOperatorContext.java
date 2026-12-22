package cn.iocoder.yudao.module.edge.service;

import cn.iocoder.yudao.framework.common.enums.UserTypeEnum;
import cn.iocoder.yudao.framework.security.core.LoginUser;
import cn.iocoder.yudao.framework.tenant.core.context.TenantContextHolder;
import cn.iocoder.yudao.module.system.api.user.AdminUserApi;
import cn.iocoder.yudao.module.system.api.user.dto.AdminUserRespDTO;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * 离线命令重放时的操作人（H2）：员工在网关断网页上的操作，写入时的登录用户换成该员工本人，
 * 各表的 creator / updater、钟房与点单的 operator_user_id、审计里看到的就是实际操作的人，而不是网关配置的那个账号。
 *
 * <p>只换"是谁"，不做权限判断：权限在签发断网凭证时已按云端真实权限写进凭证、由网关逐个接口校验；命令仍受离线白名单约束。
 * 员工编号按当前租户查，不是本品牌的员工（或已删除）则保持网关身份、记日志，不丢命令（钱已经收了）。
 */
@Component
@Slf4j
public class EdgeOperatorContext {

    private static final ThreadLocal<Long> OPERATOR = new ThreadLocal<>();

    @Resource
    private AdminUserApi edgeAdminUserApi;

    /** 当前重放命令的操作员工；不知道是谁时为空 */
    static Long currentOperatorId() {
        return OPERATOR.get();
    }

    public <T> T callAs(Long operatorUserId, Supplier<T> action) {
        AdminUserRespDTO user = operatorUserId == null ? null : edgeAdminUserApi.getUser(operatorUserId);
        if (user == null) {
            if (operatorUserId != null) {
                log.warn("[callAs][离线命令的操作人 {} 不是本品牌员工，按网关身份写入]", operatorUserId);
            }
            return action.get();
        }
        LoginUser login = new LoginUser().setId(user.getId()).setUserType(UserTypeEnum.ADMIN.getValue())
                .setTenantId(TenantContextHolder.getTenantId())
                .setInfo(Map.of(LoginUser.INFO_KEY_NICKNAME, String.valueOf(user.getNickname())));
        SecurityContext original = SecurityContextHolder.getContext();
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(new UsernamePasswordAuthenticationToken(login, null, List.of()));
        SecurityContextHolder.setContext(context);
        OPERATOR.set(user.getId());
        try {
            return action.get();
        } finally {
            OPERATOR.remove();
            SecurityContextHolder.setContext(original);
        }
    }

}
