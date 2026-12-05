package study.traffic.repository;

import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.OptionalLong;
import java.util.UUID;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import study.traffic.domain.Order;
import study.traffic.domain.enums.OrderStatus;
import study.traffic.exception.BusinessException;
import study.traffic.exception.enums.BusinessErrorCode;
import study.traffic.service.StoreReadSnapshotService;

@Repository
@RequiredArgsConstructor
public class PendingOrderWriter {
    private final JdbcTemplate jdbc;
    private final StoreReadSnapshotService snapshots;

    /**
     * Persists a {@code PENDING} order and its receipt timestamp in a minimal transaction
     * without locking {@code products} ({@code FOR SHARE}) or issuing extra clock roundtrips.
     */
    @Transactional
    public Order create(UUID id, long productId, int initialLeaseSeconds) {
        long price = resolveProductPrice(productId);
        String orderId = id.toString();
        int lease = Math.max(1, initialLeaseSeconds);

        jdbc.update("""
                INSERT INTO orders (order_id, product_id, amount, status, next_check)
                VALUES (?, ?, ?, 'PENDING', UTC_TIMESTAMP(6) + INTERVAL ? SECOND)
                """, orderId, productId, price, lease);

        jdbc.update("""
                INSERT INTO order_receipts (order_id, received_at)
                VALUES (?, UTC_TIMESTAMP(6))
                """, orderId);

        return new Order(id, OrderStatus.PENDING, price, productId);
    }

    /**
     * Claims up to {@code batchSize} due {@code PENDING} orders without cross-pod contention
     * using MySQL 8.4 {@code FOR UPDATE SKIP LOCKED}, updating their {@code next_check} lease
     * in a single deterministic batch before committing.
     */
    @Transactional
    public List<Order> claimDueOrders(int batchSize, int claimLeaseSeconds) {
        int limit = Math.max(1, batchSize);
        int lease = Math.max(2, claimLeaseSeconds);

        List<Order> claimed = jdbc.query("""
                SELECT order_id, product_id, amount
                FROM orders
                WHERE status = 'PENDING' AND next_check <= UTC_TIMESTAMP(6)
                ORDER BY next_check, order_id
                LIMIT ?
                FOR UPDATE SKIP LOCKED
                """,
                (rs, rowNum) -> new Order(
                        UUID.fromString(rs.getString(1)),
                        OrderStatus.PENDING,
                        rs.getLong(3),
                        rs.getLong(2)),
                limit);

        if (claimed.isEmpty()) {
            return List.of();
        }

        List<String> sortedIds = claimed.stream()
                .map(o -> o.orderId().toString())
                .sorted(Comparator.naturalOrder())
                .toList();

        String placeholders = String.join(",", Collections.nCopies(sortedIds.size(), "?"));
        Object[] args = new Object[sortedIds.size() + 1];
        args[0] = lease;
        for (int i = 0; i < sortedIds.size(); i++) {
            args[i + 1] = sortedIds.get(i);
        }

        jdbc.update("UPDATE orders SET next_check = UTC_TIMESTAMP(6) + INTERVAL ? SECOND "
                + "WHERE status = 'PENDING' AND order_id IN (" + placeholders + ")", args);

        return claimed;
    }

    private long resolveProductPrice(long productId) {
        OptionalLong cached = snapshots.findProductPrice(productId);
        if (cached.isPresent()) {
            return cached.getAsLong();
        }
        List<Long> dbPrice = jdbc.query(
                "SELECT price FROM products WHERE id = ?",
                (rs, rowNum) -> rs.getLong(1),
                productId);
        if (dbPrice.isEmpty()) {
            throw new BusinessException(BusinessErrorCode.PRODUCT_NOT_FOUND);
        }
        return dbPrice.getFirst();
    }
}
