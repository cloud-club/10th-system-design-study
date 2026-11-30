package study.traffic;

import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;

@Service
class OrderService {
    enum Status { PENDING, APPROVED, FAILED }
    record Order(UUID orderId, Status status, long amount, long productId) {}

    private static final Logger log = LoggerFactory.getLogger(OrderService.class);
    private final JdbcClient db;
    private final PaymentClient payments;

    OrderService(JdbcClient db, PaymentClient payments) {
        this.db = db;
        this.payments = payments;
    }

    Order order(UUID id) {
        return db.sql("SELECT order_id, status, amount, product_id FROM orders WHERE order_id = ?")
            .param(id.toString()).query((row, n) -> new Order(UUID.fromString(row.getString("order_id")),
                Status.valueOf(row.getString("status")), row.getLong("amount"), row.getLong("product_id")))
            .optional().orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown order"));
    }

    Order place(UUID id, long productId) {
        // Commit the pending order before calling the external service. A replica
        // can recover it if this request dies before the response is persisted.
        try {
            int inserted = db.sql("""
                INSERT INTO orders (order_id, product_id, amount, status, next_check)
                SELECT ?, id, price, 'PENDING', UTC_TIMESTAMP(6) + INTERVAL 45 SECOND
                FROM products WHERE id = ?
                """).param(id.toString()).param(productId).update();
            if (inserted == 0) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown product");
            }
        } catch (DuplicateKeyException duplicate) {
            var existing = order(id);
            if (existing.productId() != productId) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Order ID belongs to a different product");
            }
            return existing;
        }

        resolve(order(id), true);
        return order(id);
    }

    @Scheduled(fixedDelayString = "${payment.reconciliation-interval-ms:1000}")
    void recoverPending() {
        var due = db.sql("""
            SELECT order_id FROM orders WHERE status = 'PENDING' AND next_check <= UTC_TIMESTAMP(6)
            ORDER BY next_check, order_id LIMIT 32
            """).query(String.class).list();
        for (String id : due) {
            // Only one replica should normally poll an order at a time. An expired
            // lease is safe because all payment calls carry the original order ID.
            int claimed = db.sql("""
                UPDATE orders SET next_check = UTC_TIMESTAMP(6) + INTERVAL 45 SECOND
                WHERE order_id = ? AND status = 'PENDING' AND next_check <= UTC_TIMESTAMP(6)
                """).param(id).update();
            if (claimed == 1) {
                resolve(order(UUID.fromString(id)), false);
            }
        }
    }

    private void resolve(Order order, boolean firstAttempt) {
        var charge = new PaymentClient.Charge(order.orderId(), order.amount());
        Status status = Status.PENDING;
        try {
            var result = firstAttempt ? payments.submit(charge) : payments.reconcile(charge);
            if (result != null && charge.paymentId().equals(result.paymentId()) && result.amount() != null
                    && result.amount() == charge.amount() && result.status() != null) {
                status = result.status();
            } else {
                log.warn("Payment response did not match order {}", order.orderId());
            }
        } catch (RestClientException uncertain) {
            log.debug("Payment result pending for {}", order.orderId(), uncertain);
        }
        db.sql("""
            UPDATE orders SET status = ?, next_check = UTC_TIMESTAMP(6) + INTERVAL 2 SECOND
            WHERE order_id = ? AND status = 'PENDING'
            """).param(status.name()).param(order.orderId().toString()).update();
    }
}
