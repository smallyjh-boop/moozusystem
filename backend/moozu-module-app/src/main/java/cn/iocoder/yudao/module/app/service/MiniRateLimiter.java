package cn.iocoder.yudao.module.app.service;

import cn.iocoder.yudao.framework.common.util.servlet.ServletUtils;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;

import static cn.iocoder.yudao.framework.common.exception.enums.GlobalErrorCodeConstants.TOO_MANY_REQUESTS;
import static cn.iocoder.yudao.framework.common.exception.util.ServiceExceptionUtil.exception;

/**
 * 顾客接口限流（固定窗口，Redis 计数，多实例共用）。不用芋道 @RateLimiter：它按 IP 限流时把参数也算进键（换参数就绕过），
 * 且触发时把参数（含顾客令牌）写进日志。Redis 不可用时放行（限流只防刷，不能影响正常营业）。
 */
@Slf4j
@Component
public class MiniRateLimiter {

    private static final String PREFIX = "moozu:app:rate:";

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    /** 按来源 IP */
    public void checkIp(String action, int limit, Duration window) {
        check(action + ":ip:" + ServletUtils.getClientIP(), limit, window);
    }

    /** 按任意主体（如顾客账号 / 登录令牌编号） */
    public void check(String subject, int limit, Duration window) {
        long bucket = System.currentTimeMillis() / window.toMillis();
        String key = PREFIX + subject + ":" + bucket;
        Long n;
        try {
            n = stringRedisTemplate.opsForValue().increment(key);
            if (n != null && n == 1) {
                stringRedisTemplate.expire(key, window.multipliedBy(2));
            }
        } catch (RuntimeException e) {
            log.warn("[app] 限流计数失败，放行：{}", e.getMessage());
            return;
        }
        if (n != null && n > limit) {
            throw exception(TOO_MANY_REQUESTS);
        }
    }

}
