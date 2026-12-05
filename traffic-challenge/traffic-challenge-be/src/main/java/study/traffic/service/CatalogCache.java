package study.traffic.service;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.context.annotation.Bean;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.stereotype.Component;
import study.traffic.domain.Product;
import study.traffic.domain.ProductSales;
import study.traffic.exception.BusinessException;
import study.traffic.exception.enums.BusinessErrorCode;
import study.traffic.repository.ProductRepository;

@Component
@Slf4j
@ConditionalOnProperty(name = "traffic.cache.enabled", havingValue = "true")
public class CatalogCache implements HealthIndicator {
    static final long MAX_AGE_MS = 8000;
    static final long REFRESH_AFTER_MS = 3000;
    public record Snapshot(long createdAt, List<Product> products) {}
    private final ProductRepository products;
    private final JdbcTemplate jdbc;
    private final CatalogRedis shared;
    private final MeterRegistry registry;
    private final Clock clock;
    private final ReentrantLock refreshing = new ReentrantLock();
    private volatile Snapshot local;
    private volatile long retryAfter;

    @Autowired
    public CatalogCache(ProductRepository products, JdbcTemplate jdbc, StringRedisTemplate redis,
                        MeterRegistry registry) {
        this(products, jdbc, new CatalogRedis(redis), registry, Clock.systemUTC());
    }

    CatalogCache(ProductRepository products, JdbcTemplate jdbc, CatalogRedis shared,
                 MeterRegistry registry, Clock clock) {
        this.products = products; this.jdbc = jdbc; this.shared = shared;
        this.registry = registry; this.clock = clock;
        registry.gauge("traffic.catalog.snapshot.age.seconds", this, cache -> {
            var value = cache.local;
            return value == null ? Double.NaN : Math.max(0, cache.clock.millis() - value.createdAt()) / 1000.0;
        });
    }

    @Bean
    ThreadPoolTaskScheduler catalogScheduler() {
        var scheduler = new ThreadPoolTaskScheduler();
        scheduler.setThreadNamePrefix("catalog-refresh-");
        return scheduler;
    }

    @Scheduled(fixedDelay = 1000, scheduler = "catalogScheduler")
    public void refreshInBackground() { refresh(true); }

    @Override
    public Health health() {
        // Probes only observe local state; background refresh continues while this BE is not ready.
        return (usable(local) ? Health.up() : Health.outOfService()).build();
    }

    public List<Product> products() {
        Snapshot value = local;
        if (usable(value)) {
            count("local");
            return value.products();
        }
        refresh(false);
        value = local;
        if (usable(value)) return value.products();
        count("unavailable");
        throw new BusinessException(BusinessErrorCode.CATALOG_UNAVAILABLE);
    }

    private boolean usable(Snapshot value) {
        long age = value == null ? -1 : clock.millis() - value.createdAt();
        return age >= 0 && age < MAX_AGE_MS;
    }

    private void accept(Snapshot value) {
        Snapshot current = local;
        if (usable(value) && (current == null || value.createdAt() >= current.createdAt())) local = value;
    }

    private void refresh(boolean background) {
        if (clock.millis() < retryAfter || !refreshing.tryLock()) return;
        String token = UUID.randomUUID().toString();
        boolean acquired = false;
        boolean redisAvailable = true;
        try {
            if (!background && usable(local)) return;
            try {
                Snapshot value = shared.read();
                accept(value);
                if (usable(value) && (!background || clock.millis() - value.createdAt() < REFRESH_AFTER_MS)) {
                    count("redis");
                    return;
                }
                acquired = shared.acquire(token);
                if (!acquired) return; // Other BE refreshes; never fan out DB reads for a cache miss.
            } catch (RuntimeException unavailable) {
                redisAvailable = false;
                count("redis_error");
                log.debug("Redis unavailable; one DB refresh per BE", unavailable);
            }
            if (!redisAvailable && usable(local) && clock.millis() - local.createdAt() < REFRESH_AFTER_MS) return;
            Snapshot fresh = load();
            if (!usable(fresh)) {
                count("slow_refresh");
                return; // A slow query must not make an already stale snapshot look fresh.
            }
            if (redisAvailable) {
                try {
                    if (!shared.publish(token, fresh)) {
                        count("publish_rejected");
                        try { accept(shared.read()); }
                        catch (RuntimeException unavailable) { log.debug("Unable to read winning snapshot", unavailable); }
                        return; // Expired lease / newer publisher: discard this result locally too.
                    }
                } catch (RuntimeException unavailable) {
                    count("redis_error");
                    log.debug("Shared publication failed; using fresh local result", unavailable);
                }
            }
            accept(fresh);
            count("database");
        } catch (RuntimeException failure) {
            retryAfter = clock.millis() + 1000;
            count("refresh_error");
            log.warn("Catalog refresh failed; only a still-fresh snapshot may be served", failure);
        } finally {
            if (acquired) {
                try { shared.release(token); }
                catch (RuntimeException unavailable) { log.debug("Refresh lease will expire", unavailable); }
            }
            refreshing.unlock();
        }
    }

    private Snapshot load() {
        long startedAt = clock.millis();
        Map<Long, ProductSales> totals = jdbc.query("""
                select product_id, count(*) as quantity, coalesce(sum(amount), 0) as amount
                from orders where status = 'APPROVED' group by product_id
                """, (rs, row) -> Map.entry(rs.getLong("product_id"),
                        new ProductSales(rs.getLong("quantity"), rs.getLong("amount"))))
                .stream().collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
        List<Product> result = products.findAllByOrderByIdAsc().stream().map(entity -> entity.toProduct())
                .map(product -> product.withSales(totals.getOrDefault(product.id(), new ProductSales(0, 0))))
                .toList();
        return new Snapshot(startedAt, result);
    }

    private void count(String result) { registry.counter("traffic.catalog.cache", "result", result).increment(); }
    public long totalSales() { return products().stream().mapToLong(Product::approvedSalesAmount).sum(); }
}
