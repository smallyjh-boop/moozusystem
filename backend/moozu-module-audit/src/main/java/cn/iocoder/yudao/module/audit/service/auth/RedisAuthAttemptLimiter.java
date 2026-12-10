package cn.iocoder.yudao.module.audit.service.auth;

import cn.iocoder.yudao.module.audit.framework.AuditProperties;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;

/** Redis 计数（键 moozu:audit:auth-fail:{tenant}:{user}，首次失败设置过期） */
@Slf4j
@Component
public class RedisAuthAttemptLimiter implements AuthAttemptLimiter {

    @Resource
    private StringRedisTemplate stringRedisTemplate;
    @Resource
    private AuditProperties auditProperties;

    private static String redisKey(Long tenantId, Long userId) {
        return "moozu:audit:auth-fail:" + tenantId + ":" + userId;
    }

    @Override
    public boolean isLocked(Long tenantId, Long userId) {
        if (userId == null) {
            return false;
        }
        try {
            String v = stringRedisTemplate.opsForValue().get(redisKey(tenantId, userId));
            return v != null && Long.parseLong(v) >= auditProperties.getMaxFailures();
        } catch (RuntimeException e) {
            log.warn("[audit] 读取授权码错误次数失败：{}", e.getMessage());
            return false;
        }
    }

    @Override
    public void recordFailure(Long tenantId, Long userId) {
        if (userId == null) {
            return;
        }
        try {
            String k = redisKey(tenantId, userId);
            Long n = stringRedisTemplate.opsForValue().increment(k);
            if (n != null && n == 1) {
                stringRedisTemplate.expire(k, Duration.ofSeconds(auditProperties.getFailureWindowSeconds()));
            }
        } catch (RuntimeException e) {
            log.warn("[audit] 记录授权码错误次数失败：{}", e.getMessage());
        }
    }

}
