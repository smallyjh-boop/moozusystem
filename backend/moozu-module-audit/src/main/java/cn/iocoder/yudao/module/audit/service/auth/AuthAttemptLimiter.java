package cn.iocoder.yudao.module.audit.service.auth;

/** 授权码错误次数限制（防暴力猜码）：按租户 + 用户计数，窗口内超过上限即锁定 */
public interface AuthAttemptLimiter {

    boolean isLocked(Long tenantId, Long userId);

    void recordFailure(Long tenantId, Long userId);

}
