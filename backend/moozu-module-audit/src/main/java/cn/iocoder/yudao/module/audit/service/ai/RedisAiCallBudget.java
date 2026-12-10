package cn.iocoder.yudao.module.audit.service.ai;

import cn.iocoder.yudao.module.platform.api.entitlement.EntitlementApi;
import cn.iocoder.yudao.module.platform.api.entitlement.QuotaKey;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;

/**
 * Redis 实现：
 * <ul>
 *     <li>每日调用次数：键 moozu:audit:ai-calls:{tenant}:{store}:{UTC 日期}，保留 2 天</li>
 *     <li>token 用量：哈希 moozu:audit:ai-tokens:{tenant}:{yyyy-MM}，字段 {model}:in / {model}:out / {model}:calls，保留 400 天</li>
 *     <li>平台计量：每次计费调用 {@link EntitlementApi#consume}(AI_CALLS, 1)，超出套餐配额记超额、下张账单计费（不阻断）</li>
 * </ul>
 * Redis 不可用时放行（宁可多调一次也不让日报失败），并写日志。
 */
@Slf4j
@Component
public class RedisAiCallBudget implements AiCallBudget {

    @Resource
    private StringRedisTemplate stringRedisTemplate;
    @Resource
    private EntitlementApi aiReportEntitlementApi;

    @Override
    public boolean tryAcquire(Long tenantId, Long storeId, int limit) {
        if (limit <= 0) {
            return true;
        }
        String key = "moozu:audit:ai-calls:" + tenantId + ":" + storeId + ":" + LocalDate.now(ZoneOffset.UTC);
        try {
            Long n = stringRedisTemplate.opsForValue().increment(key);
            if (n != null && n == 1) {
                stringRedisTemplate.expire(key, Duration.ofDays(2));
            }
            return n == null || n <= limit;
        } catch (RuntimeException e) {
            log.warn("[report] 读取 AI 调用次数失败，放行：{}", e.getMessage());
            return true;
        }
    }

    @Override
    public void recordUsage(Long tenantId, Long storeId, String model, long inputTokens, long outputTokens) {
        log.info("[report] AI 日报调用 品牌 {} 门店 {} 模型 {} 输入 {} token 输出 {} token", tenantId, storeId, model,
                inputTokens, outputTokens);
        String key = "moozu:audit:ai-tokens:" + tenantId + ":" + LocalDate.now(ZoneOffset.UTC).toString().substring(0, 7);
        try {
            stringRedisTemplate.opsForHash().increment(key, model + ":in", inputTokens);
            stringRedisTemplate.opsForHash().increment(key, model + ":out", outputTokens);
            stringRedisTemplate.opsForHash().increment(key, model + ":calls", 1);
            stringRedisTemplate.expire(key, Duration.ofDays(400));
        } catch (RuntimeException e) {
            log.warn("[report] 记录 AI token 用量失败：{}", e.getMessage());
        }
        try {
            aiReportEntitlementApi.consume(QuotaKey.AI_CALLS, 1);
        } catch (RuntimeException e) {
            log.warn("[report] 记录 AI 调用计量失败：{}", e.getMessage());
        }
    }

}
