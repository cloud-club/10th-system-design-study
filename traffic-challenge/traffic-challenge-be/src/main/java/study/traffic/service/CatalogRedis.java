package study.traffic.service;

import java.time.Duration;
import java.util.List;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import tools.jackson.databind.json.JsonMapper;

/** Ownership is checked in the same Redis operation that publishes the snapshot. */
final class CatalogRedis {
    static final String KEY = "traffic:b:catalog:v1";
    static final String LOCK = "traffic:b:catalog:refresh";
    static final DefaultRedisScript<Long> PUBLISH = new DefaultRedisScript<>("""
        if redis.call('GET', KEYS[2]) ~= ARGV[1] then return 0 end
        local old = redis.call('GET', KEYS[1])
        if old then
            local ok, value = pcall(cjson.decode, old)
            if ok and tonumber(value.createdAt) > tonumber(ARGV[2]) then return 0 end
        end
        redis.call('SET', KEYS[1], ARGV[3], 'PX', ARGV[4])
        return 1
        """, Long.class);
    static final DefaultRedisScript<Long> RELEASE = new DefaultRedisScript<>("""
        if redis.call('GET', KEYS[1]) == ARGV[1] then return redis.call('DEL', KEYS[1]) end
        return 0
        """, Long.class);
    private final StringRedisTemplate redis;
    private final JsonMapper json = new JsonMapper();

    CatalogRedis(StringRedisTemplate redis) { this.redis = redis; }

    CatalogCache.Snapshot read() {
        String value = redis.opsForValue().get(KEY);
        return value == null ? null : json.readValue(value, CatalogCache.Snapshot.class);
    }

    boolean acquire(String token) {
        return Boolean.TRUE.equals(redis.opsForValue().setIfAbsent(LOCK, token, Duration.ofSeconds(10)));
    }

    boolean publish(String token, CatalogCache.Snapshot snapshot) {
        return Long.valueOf(1).equals(redis.execute(PUBLISH, List.of(KEY, LOCK), token,
                Long.toString(snapshot.createdAt()), json.writeValueAsString(snapshot), "8000"));
    }

    void release(String token) { redis.execute(RELEASE, List.of(LOCK), token); }
}
