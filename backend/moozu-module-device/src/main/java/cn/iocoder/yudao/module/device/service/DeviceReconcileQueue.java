package cn.iocoder.yudao.module.device.service;

import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.util.Set;

/**
 * 待对账门店集合（Redis SET，元素"租户:门店"）：期望状态变化、交易事件、全量修正时加入；
 * 对账任务处理后，门店内全部收敛才移出。多节点共享，避免每次扫描全部租户。
 */
@Slf4j
@Component
public class DeviceReconcileQueue {

    static final String KEY = "moozu:device:reconcile:stores";

    @Resource
    private StringRedisTemplate stringRedisTemplate;

    public record StoreRef(Long tenantId, Long storeId) {
    }

    public void markDirty(Long tenantId, Long storeId) {
        try {
            stringRedisTemplate.opsForSet().add(KEY, tenantId + ":" + storeId);
        } catch (RuntimeException e) {
            log.warn("[device] 标记待对账门店失败：{}", e.getMessage());
        }
    }

    public Set<String> members() {
        Set<String> m = stringRedisTemplate.opsForSet().members(KEY);
        return m == null ? Set.of() : m;
    }

    public void remove(String member) {
        stringRedisTemplate.opsForSet().remove(KEY, member);
    }

    public static StoreRef parse(String member) {
        int i = member.indexOf(':');
        return new StoreRef(Long.valueOf(member.substring(0, i)), Long.valueOf(member.substring(i + 1)));
    }

}
