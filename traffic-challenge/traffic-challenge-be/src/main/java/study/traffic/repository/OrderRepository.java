package study.traffic.repository;

import lombok.RequiredArgsConstructor;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import study.traffic.domain.Order;
import study.traffic.domain.enums.OrderStatus;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class OrderRepository {
    private final JdbcClient db;

    public Optional<Order> find(UUID id) {
        return db.sql("SELECT order_id, status, amount, product_id FROM orders WHERE order_id = ?")
                .param(id.toString())
                .query(
                        (row, n) ->
                                new Order(
                                        UUID.fromString(row.getString("order_id")),
                                        OrderStatus.valueOf(row.getString("status")),
                                        row.getLong("amount"),
                                        row.getLong("product_id")))
                .optional();
    }

    public boolean insertFromProduct(UUID id, long productId) {
        return db.sql(
                                """
INSERT INTO orders (order_id, product_id, amount, status, next_check)
SELECT ?, id, price, 'PENDING', UTC_TIMESTAMP(6) + INTERVAL 45 SECOND
FROM products WHERE id = ?
""")
                        .param(id.toString())
                        .param(productId)
                        .update()
                == 1;
    }

    public List<UUID> dueForReconciliation() {
        return db.sql(
                        """
SELECT order_id FROM orders WHERE status = 'PENDING' AND next_check <= UTC_TIMESTAMP(6)
ORDER BY next_check, order_id LIMIT 32
""")
                .query((row, n) -> UUID.fromString(row.getString("order_id")))
                .list();
    }

    public boolean claim(UUID id) {
        return db.sql(
                                """
UPDATE orders SET next_check = UTC_TIMESTAMP(6) + INTERVAL 45 SECOND
WHERE order_id = ? AND status = 'PENDING' AND next_check <= UTC_TIMESTAMP(6)
""")
                        .param(id.toString())
                        .update()
                == 1;
    }

    public void updatePending(UUID id, OrderStatus status) {
        db.sql(
                        """
UPDATE orders SET status = ?, next_check = UTC_TIMESTAMP(6) + INTERVAL 2 SECOND
WHERE order_id = ? AND status = 'PENDING'
""")
                .param(status.name())
                .param(id.toString())
                .update();
    }
}
