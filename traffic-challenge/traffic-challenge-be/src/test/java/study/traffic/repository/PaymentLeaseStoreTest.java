package study.traffic.repository;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import study.traffic.domain.enums.OrderStatus;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

public class PaymentLeaseStoreTest {
    public static LocalDateTime utcTimestamp(int precision) {
        return LocalDateTime.now(ZoneOffset.UTC);
    }

    @Test
    void expiredAndReplacedClaimsCannotWriteAndApprovalAddsSalesOnce() {
        try (var data = database()) {
            var db = new JdbcTemplate(data);
            var tx = new TransactionTemplate(new DataSourceTransactionManager(data));
            var store = new PaymentLeaseStore(db);
            UUID orderId = insertOrder(db, false, 900);

            var first = tx.execute(status -> store.claim(orderId));
            assertTrue(first.first());
            assertTrue(db.queryForObject("SELECT payment_attempted FROM orders", Boolean.class));
            assertNull(tx.execute(status -> store.claim(orderId)));

            db.update("UPDATE orders SET next_check = TIMESTAMP '2000-01-01 00:00:00'");
            assertEquals(0, tx.<Integer>execute(status -> store.finish(first, OrderStatus.APPROVED)));

            var replacement = tx.execute(status -> store.claim(orderId));
            assertFalse(replacement.first());
            assertNotEquals(first.token(), replacement.token());
            assertEquals(0, tx.<Integer>execute(status -> store.finish(first, OrderStatus.FAILED)));
            assertEquals(1, tx.<Integer>execute(status -> store.finish(replacement, OrderStatus.APPROVED)));
            assertEquals(0, tx.<Integer>execute(status -> store.finish(replacement, OrderStatus.APPROVED)));
            assertEquals("APPROVED", db.queryForObject("SELECT status FROM orders", String.class));
            assertTotals(db, 1, 900);

            UUID next = insertOrder(db, false, 100);
            var nextClaim = tx.execute(status -> store.claim(next));
            assertEquals(1, tx.<Integer>execute(status -> store.finish(nextClaim, OrderStatus.APPROVED)));
            assertTotals(db, 2, 1000);
        }
    }

    @Test
    void salesWriteFailureRollsBackApproval() {
        try (var data = database()) {
            var db = new JdbcTemplate(data);
            var tx = new TransactionTemplate(new DataSourceTransactionManager(data));
            var store = new PaymentLeaseStore(db);
            UUID orderId = insertOrder(db, true, 900);
            var claim = tx.execute(status -> store.claim(orderId));
            assertFalse(claim.first());

            db.execute("DROP TABLE product_sales_totals");
            assertThrows(DataAccessException.class,
                    () -> tx.execute(status -> store.finish(claim, OrderStatus.APPROVED)));
            assertEquals("PENDING", db.queryForObject("SELECT status FROM orders", String.class));
            assertEquals(claim.token().toString(),
                    db.queryForObject("SELECT processing_token FROM orders", String.class));
        }
    }

    private static SingleConnectionDataSource database() {
        var data = new SingleConnectionDataSource("jdbc:h2:mem:" + UUID.randomUUID() + ";MODE=MySQL", true);
        var db = new JdbcTemplate(data);
        db.execute("CREATE ALIAS UTC_TIMESTAMP FOR 'study.traffic.repository.PaymentLeaseStoreTest.utcTimestamp'");
        db.execute("""
                CREATE TABLE orders (
                    order_id CHAR(36) PRIMARY KEY, product_id BIGINT, amount BIGINT, status VARCHAR(12),
                    next_check TIMESTAMP(6), payment_attempted BOOLEAN, processing_token CHAR(36)
                )
                """);
        db.execute("""
                CREATE TABLE product_sales_totals (
                    product_id BIGINT PRIMARY KEY, approved_order_count BIGINT, approved_sales_amount BIGINT
                )
                """);
        return data;
    }

    private static UUID insertOrder(JdbcTemplate db, boolean attempted, long amount) {
        UUID id = UUID.randomUUID();
        db.update("""
                INSERT INTO orders (order_id, product_id, amount, status, next_check, payment_attempted)
                VALUES (?, 1, ?, 'PENDING', TIMESTAMP '2000-01-01 00:00:00', ?)
                """, id.toString(), amount, attempted);
        return id;
    }

    private static void assertTotals(JdbcTemplate db, long count, long amount) {
        assertEquals(count, db.queryForObject("SELECT approved_order_count FROM product_sales_totals", Long.class));
        assertEquals(amount, db.queryForObject("SELECT approved_sales_amount FROM product_sales_totals", Long.class));
    }
}
