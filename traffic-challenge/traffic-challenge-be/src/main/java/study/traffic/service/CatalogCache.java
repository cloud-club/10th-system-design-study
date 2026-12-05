package study.traffic.service;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import study.traffic.domain.Product;
import study.traffic.domain.ProductSales;
import study.traffic.repository.ProductRepository;
import tools.jackson.databind.json.JsonMapper;

@Component
@Slf4j
@ConditionalOnProperty(name = "traffic.cache.enabled", havingValue = "true")
public class CatalogCache {
    private static final String KEY = "traffic:b:catalog:v1";
    public record Snapshot(long createdAt, List<Product> products) {}
    private final ProductRepository products;
    private final JdbcTemplate jdbc;
    private final StringRedisTemplate redis;
    private final MeterRegistry registry;
    private final JsonMapper json = new JsonMapper();
    private Snapshot local;
    private long checkedAt;

    public CatalogCache(ProductRepository products, JdbcTemplate jdbc, StringRedisTemplate redis,
                        MeterRegistry registry) {
        this.products = products; this.jdbc = jdbc; this.redis = redis; this.registry = registry;
    }

    // Single flight also bounds DB fallback to one refresh/second per BE when Redis is down.
    public synchronized List<Product> products() {
        long now = System.currentTimeMillis();
        if (local != null && now - checkedAt < 1000 && now - local.createdAt() < 8000) {
            registry.counter("traffic.catalog.cache", "result", "local").increment();
            return local.products();
        }
        try {
            String value = redis.opsForValue().get(KEY);
            if (value != null) {
                Snapshot shared = json.readValue(value, Snapshot.class);
                if (shared.createdAt() <= now && now - shared.createdAt() < 8000) {
                    local = shared; checkedAt = now;
                    registry.counter("traffic.catalog.cache", "result", "redis").increment();
                    return shared.products();
                }
            }
        } catch (RuntimeException unavailable) {
            log.debug("Shared catalog unavailable; refreshing from DB", unavailable);
        }
        Map<Long, ProductSales> totals = jdbc.query("""
                select product_id, count(*) as quantity, coalesce(sum(amount), 0) as amount
                from orders where status = 'APPROVED' group by product_id
                """, (rs, row) -> Map.entry(rs.getLong("product_id"),
                        new ProductSales(rs.getLong("quantity"), rs.getLong("amount"))))
                .stream().collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
        List<Product> result = products.findAllByOrderByIdAsc().stream()
                .map(entity -> entity.toProduct())
                .map(product -> product.withSales(totals.getOrDefault(product.id(), new ProductSales(0, 0))))
                .toList();
        local = new Snapshot(now, result); checkedAt = now;
        try {
            redis.opsForValue().set(KEY, json.writeValueAsString(local), Duration.ofSeconds(5));
        } catch (RuntimeException unavailable) {
            log.debug("Unable to cache catalog", unavailable);
        }
        registry.counter("traffic.catalog.cache", "result", "database").increment();
        return result;
    }

    public long totalSales() { return products().stream().mapToLong(Product::approvedSalesAmount).sum(); }
}
