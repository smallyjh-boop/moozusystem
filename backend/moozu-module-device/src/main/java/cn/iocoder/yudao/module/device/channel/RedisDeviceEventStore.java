package cn.iocoder.yudao.module.device.channel;

import cn.iocoder.yudao.framework.common.util.json.JsonUtils;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Redis 事件队列（多实例共享：设备的长轮询连到任一实例都能取到下发的事件）。
 * 每台设备三个键：{@code moozu:device:ev:<设备>:z}（有序集合 消息 ID → 入队序号，同 ID 重发移到队尾）、
 * {@code :h}（哈希 消息 ID → 事件 JSON）、{@code :seq}（序号计数）；都带 TTL（事件是 QoS 0，过期即丢，业务层重发）。
 * 入队 / 取走都是 Lua 原子操作：两个实例同时轮询同一设备也只有一个取到。
 * 要求单节点 / 主备 Redis（取走脚本一次操作多台设备的键，不适用 Redis Cluster）。
 */
public class RedisDeviceEventStore implements DeviceEventStore {

    static final String PREFIX = "moozu:device:ev:";

    private static final DefaultRedisScript<Long> OFFER = new DefaultRedisScript<>("""
            local s = redis.call('incr', KEYS[3])
            redis.call('zadd', KEYS[1], s, ARGV[1])
            redis.call('hset', KEYS[2], ARGV[1], ARGV[2])
            local n = redis.call('zcard', KEYS[1]) - tonumber(ARGV[3])
            local dropped = 0
            if n > 0 then
              local old = redis.call('zrange', KEYS[1], 0, n - 1)
              redis.call('zremrangebyrank', KEYS[1], 0, n - 1)
              for _, m in ipairs(old) do redis.call('hdel', KEYS[2], m) end
              dropped = #old
            end
            for i = 1, 3 do redis.call('pexpire', KEYS[i], ARGV[4]) end
            return dropped
            """, Long.class);

    /** KEYS 为 z1,h1,z2,h2,...；返回扁平列表：每台设备先是条数，再是该设备的事件 JSON */
    @SuppressWarnings("rawtypes")
    private static final DefaultRedisScript<List> DRAIN = new DefaultRedisScript<>("""
            local out = {}
            for i = 1, #KEYS, 2 do
              local ids = redis.call('zrange', KEYS[i], 0, -1)
              out[#out + 1] = #ids
              if #ids > 0 then
                local vals = redis.call('hmget', KEYS[i + 1], unpack(ids))
                for j = 1, #ids do
                  local v = vals[j]
                  if not v then v = '' end
                  out[#out + 1] = v
                end
                redis.call('del', KEYS[i], KEYS[i + 1])
              end
            end
            return out
            """, List.class);

    private final StringRedisTemplate redis;
    private final long ttlMs;

    public RedisDeviceEventStore(StringRedisTemplate redis, long ttlMs) {
        this.redis = redis;
        this.ttlMs = ttlMs;
    }

    @Override
    public int offer(Long deviceId, DeviceChannel.DeviceEventMessage event, int maxQueued) {
        Long dropped = redis.execute(OFFER, List.of(z(deviceId), h(deviceId), PREFIX + deviceId + ":seq"),
                event.msgId(), JsonUtils.toJsonString(event), String.valueOf(maxQueued), String.valueOf(ttlMs));
        return dropped == null ? 0 : dropped.intValue();
    }

    @Override
    public Map<Long, List<DeviceChannel.DeviceEventMessage>> drain(Collection<Long> deviceIds) {
        Map<Long, List<DeviceChannel.DeviceEventMessage>> out = new LinkedHashMap<>();
        if (deviceIds.isEmpty()) {
            return out;
        }
        List<Long> ids = new ArrayList<>(deviceIds);
        List<String> keys = new ArrayList<>(ids.size() * 2);
        for (Long id : ids) {
            keys.add(z(id));
            keys.add(h(id));
        }
        List<?> flat = redis.execute(DRAIN, keys);
        if (flat == null) {
            return out;
        }
        int p = 0;
        for (Long id : ids) {
            int n = Integer.parseInt(String.valueOf(flat.get(p++)));
            List<DeviceChannel.DeviceEventMessage> list = new ArrayList<>(n);
            for (int i = 0; i < n; i++) {
                Object json = flat.get(p++);
                if (json instanceof String s && !s.isEmpty()) {
                    list.add(JsonUtils.parseObject(s, DeviceChannel.DeviceEventMessage.class));
                }
            }
            if (!list.isEmpty()) {
                out.put(id, list);
            }
        }
        return out;
    }

    @Override
    public void clear(Long deviceId) {
        redis.delete(List.of(z(deviceId), h(deviceId)));
    }

    private static String z(Long deviceId) {
        return PREFIX + deviceId + ":z";
    }

    private static String h(Long deviceId) {
        return PREFIX + deviceId + ":h";
    }

}
