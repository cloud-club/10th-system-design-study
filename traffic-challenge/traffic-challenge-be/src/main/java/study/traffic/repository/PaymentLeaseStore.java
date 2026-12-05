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
    // Earlier PENDING rows may already have reached the payment ledger.
    static final LocalDateTime FIRST = LocalDateTime.of(1970, 1, 1, 0, 0);
    public record Claim(Order order, LocalDateTime until, boolean first) {}
    private final JdbcTemplate db;

    @Transactional
    public Claim claim(UUID id) {
        var matches = db.query("""
                SELECT amount, product_id, next_check, UTC_TIMESTAMP(6) + INTERVAL 8 SECOND AS lease_end
                FROM orders WHERE order_id=? AND status='PENDING' AND next_check<=UTC_TIMESTAMP(6)
                FOR UPDATE
                """, (rs, n) -> new Claim(new Order(id, OrderStatus.PENDING, rs.getLong("amount"),
                        rs.getLong("product_id")), rs.getObject("lease_end", LocalDateTime.class),
                        FIRST.equals(rs.getObject("next_check", LocalDateTime.class))), id.toString());
        if (matches.isEmpty()) return null;
        var claim = matches.getFirst();
        db.update("UPDATE orders SET next_check=? WHERE order_id=?", claim.until(), id.toString());
        return claim;
    }

    @Transactional
    public int finish(UUID id, LocalDateTime lease, OrderStatus status) {
        return db.update("""
                UPDATE orders SET status=?, next_check=UTC_TIMESTAMP(6) + INTERVAL 1 SECOND
                WHERE order_id=? AND next_check=? AND status='PENDING'
                """, status.name(), id.toString(), lease);
    }
}
