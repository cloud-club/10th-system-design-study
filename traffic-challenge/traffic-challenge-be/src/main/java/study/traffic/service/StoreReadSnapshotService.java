package study.traffic.service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.DependsOn;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import study.traffic.config.TrafficProperties.SnapshotSettings;
import study.traffic.domain.PresenceCount;
import study.traffic.domain.Product;
import study.traffic.domain.ProductSales;
import study.traffic.domain.Sales;

/**
 * Maintains an immutable, lock-free in-memory read snapshot updated in the background.
 *
 * <p>All read endpoints ({@code GET /api/products}, {@code GET /api/products/{id}},
 * {@code GET /api/statistics/sales}, {@code GET /api/presence},
 * {@code GET /api/products/{id}/presence}) read exclusively from {@link #current}
 * with zero database queries on request threads and zero cache-stampede risk.
 */
@Slf4j
@Service
@DependsOn("databaseIndexInitializer")
public class StoreReadSnapshotService {
    private static final PresenceCount ZERO_PRESENCE = new PresenceCount(0);
    private static final ProductSales ZERO_SALES = new ProductSales(0, 0);

    private record ProductMeta(long id, String name, String description, long price, long listPrice) {
        Product toProduct(ProductSales sales) {
            return new Product(id, name, description, price, listPrice,
                    sales.approvedOrderCount(), sales.approvedSalesAmount());
        }
    }

    private record Snapshot(
            List<Product> products,
            Map<Long, Product> productsById,
            Sales totalSales,
            PresenceCount activeUsers,
            Map<Long, PresenceCount> productPresence) {}

    private final JdbcTemplate jdbc;
    private final Timer refreshTimer;

    private volatile List<ProductMeta> productMetas = List.of();
    private volatile Snapshot current = new Snapshot(
            List.of(), Map.of(), new Sales(0), ZERO_PRESENCE, Map.of());

    public StoreReadSnapshotService(
            JdbcTemplate jdbc,
            SnapshotSettings settings,
            MeterRegistry registry) {
        this.jdbc = jdbc;
        this.refreshTimer = Timer.builder("traffic.snapshot.refresh")
                .description("Background read snapshot refresh duration")
                .register(registry);
    }

    @PostConstruct
    public void initialize() {
        refreshProductMetadata();
        refreshDynamicSnapshot();
    }

    @Scheduled(
            fixedDelayString = "${store.snapshot.product-refresh-interval-ms:30000}",
            initialDelayString = "${store.snapshot.product-refresh-interval-ms:30000}",
            scheduler = "snapshotTaskScheduler")
    public void scheduledProductMetadataRefresh() {
        try {
            refreshProductMetadata();
        } catch (Exception ex) {
            log.warn("Product metadata refresh failed; keeping previous metadata", ex);
        }
    }

    @Scheduled(
            fixedDelayString = "${store.snapshot.refresh-interval-ms:1000}",
            initialDelayString = "${store.snapshot.refresh-interval-ms:1000}",
            scheduler = "snapshotTaskScheduler")
    public void scheduledDynamicRefresh() {
        try {
            refreshDynamicSnapshot();
        } catch (Exception ex) {
            log.warn("Read snapshot refresh failed; keeping previous snapshot", ex);
        }
    }

    public void refreshProductMetadata() {
        String sql = """
                SELECT p.id, p.name, p.description, p.price, lp.original_price
                FROM products p
                LEFT JOIN product_list_prices lp ON lp.product_id = p.id
                ORDER BY p.id ASC
                """;
        List<ProductMeta> loaded = jdbc.query(sql, (rs, rowNum) -> {
            long id = rs.getLong(1);
            String name = rs.getString(2);
            String description = rs.getString(3);
            long price = rs.getLong(4);
            long rawOriginal = rs.getLong(5);
            long listPrice = rs.wasNull() ? price : Math.max(price, rawOriginal);
            return new ProductMeta(id, name, description, price, listPrice);
        });
        this.productMetas = List.copyOf(loaded);
    }

    /**
     * Executes strictly 3 covering-index queries per refresh cycle:
     * 1) Approved sales grouped by product (simultaneously derives total sales amount)
     * 2) Global active user count (30s window)
     * 3) Per-product active user counts (30s window)
     */
    public void refreshDynamicSnapshot() {
        refreshTimer.record(() -> {
            List<ProductMeta> metas = this.productMetas;
            if (metas.isEmpty()) {
                refreshProductMetadata();
                metas = this.productMetas;
            }

            Map<Long, ProductSales> salesByProduct = new HashMap<>(metas.size() * 2);
            long[] totalApprovedAmount = {0L};
            jdbc.query("""
                    SELECT product_id, COUNT(*), COALESCE(SUM(amount), 0)
                    FROM orders
                    WHERE status = 'APPROVED'
                    GROUP BY product_id
                    """, rs -> {
                long productId = rs.getLong(1);
                long count = rs.getLong(2);
                long sum = rs.getLong(3);
                salesByProduct.put(productId, new ProductSales(count, sum));
                totalApprovedAmount[0] += sum;
            });

            Long globalCount = jdbc.queryForObject("""
                    SELECT COUNT(DISTINCT user_id)
                    FROM presence_sessions
                    WHERE last_seen > UTC_TIMESTAMP(6) - INTERVAL 30 SECOND
                    """, Long.class);
            PresenceCount activeUsers = new PresenceCount(globalCount == null ? 0L : globalCount);

            Map<Long, PresenceCount> byProductPresence = new HashMap<>(metas.size() * 2);
            jdbc.query("""
                    SELECT product_id, COUNT(DISTINCT user_id)
                    FROM presence_sessions
                    WHERE product_id IS NOT NULL
                      AND last_seen > UTC_TIMESTAMP(6) - INTERVAL 30 SECOND
                    GROUP BY product_id
                    """, (org.springframework.jdbc.core.RowCallbackHandler) rs ->
                    byProductPresence.put(rs.getLong(1), new PresenceCount(rs.getLong(2))));

            List<Product> products = new ArrayList<>(metas.size());
            Map<Long, Product> productsById = new HashMap<>(metas.size() * 2);
            for (ProductMeta meta : metas) {
                Product product = meta.toProduct(salesByProduct.getOrDefault(meta.id(), ZERO_SALES));
                products.add(product);
                productsById.put(meta.id(), product);
            }

            this.current = new Snapshot(
                    Collections.unmodifiableList(products),
                    Collections.unmodifiableMap(productsById),
                    new Sales(totalApprovedAmount[0]),
                    activeUsers,
                    Collections.unmodifiableMap(byProductPresence));
        });
    }

    public List<Product> products() {
        return current.products();
    }

    public Optional<Product> findProduct(long id) {
        return Optional.ofNullable(current.productsById().get(id));
    }

    public OptionalLong findProductPrice(long id) {
        Product product = current.productsById().get(id);
        return product == null ? OptionalLong.empty() : OptionalLong.of(product.price());
    }

    public boolean hasProduct(long id) {
        return current.productsById().containsKey(id);
    }

    public Sales totalSales() {
        return current.totalSales();
    }

    public PresenceCount activeUsers() {
        return current.activeUsers();
    }

    public PresenceCount activeUsersForProduct(long productId) {
        return current.productPresence().getOrDefault(productId, ZERO_PRESENCE);
    }
}
