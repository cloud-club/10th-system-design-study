package study.traffic.repository;

import java.time.LocalDateTime;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import study.traffic.domain.Order;
import study.traffic.domain.enums.OrderStatus;

@Repository
@RequiredArgsConstructor
public class PaymentLeaseStore {
    static final LocalDateTime IMMEDIATELY_DUE = LocalDateTime.of(1970, 1, 1, 0, 0);
    public record Claim(Order order, UUID token, boolean first) {}

    private static final int LEASE_SECONDS = 40;
    private final JdbcTemplate db;

    @Transactional
    public Claim claim(UUID id) {
        UUID token = UUID.randomUUID();
        var matches = db.query("""
                SELECT amount, product_id, payment_attempted FROM orders
                WHERE order_id = ? AND status = 'PENDING' AND next_check <= UTC_TIMESTAMP(6)
                FOR UPDATE
                """, (rs, n) -> new Claim(new Order(id, OrderStatus.PENDING, rs.getLong("amount"),
                        rs.getLong("product_id")), token, !rs.getBoolean("payment_attempted")), id.toString());
        if (matches.isEmpty()) {
            return null;
        }
        var claim = matches.getFirst();
        db.update("""
                UPDATE orders
                SET next_check = TIMESTAMPADD(SECOND, ?, UTC_TIMESTAMP(6)),
                    processing_token = ?, payment_attempted = TRUE
                WHERE order_id = ?
                """, LEASE_SECONDS, token.toString(), id.toString());
        return claim;
    }

    @Transactional
    public int finish(Claim claim, OrderStatus status) {
        Order order = claim.order();
        int updated = db.update("""
                UPDATE orders
                SET status = ?, next_check = TIMESTAMPADD(SECOND, 1, UTC_TIMESTAMP(6)),
                    processing_token = NULL
                WHERE order_id = ? AND status = 'PENDING' AND processing_token = ?
                  AND next_check > UTC_TIMESTAMP(6)
                """, status.name(), order.orderId().toString(), claim.token().toString());
        if (updated == 1 && status == OrderStatus.APPROVED) {
            db.update("""
                    INSERT INTO product_sales_totals (product_id, approved_order_count, approved_sales_amount)
                    VALUES (?, 1, ?)
                    ON DUPLICATE KEY UPDATE approved_order_count = approved_order_count + 1,
                                            approved_sales_amount = approved_sales_amount + ?
                    """, order.productId(), order.amount(), order.amount());
        }
        return updated;
    }
}
