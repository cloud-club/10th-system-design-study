package study.traffic.service;

import java.time.LocalDateTime;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import study.traffic.client.PaymentStream;

@Component
@RequiredArgsConstructor
class PendingOrderRecovery {
    private static final int PAGE_SIZE = 32;
    private final JdbcTemplate db;
    private final PaymentStream stream;
    private record Cursor(LocalDateTime nextCheck, String orderId) {}
    private Cursor cursor;

    @Scheduled(fixedDelayString = "${payment.reconciliation-interval-ms:1000}")
    void run() {
        String sql = """
                SELECT next_check, order_id FROM orders
                WHERE status='PENDING' AND next_check <= CURRENT_TIMESTAMP(6)
                """;
        Object[] args = {PAGE_SIZE};
        if (cursor != null) {
            sql += " AND (next_check > ? OR (next_check = ? AND order_id > ?))";
            args = new Object[]{cursor.nextCheck(), cursor.nextCheck(), cursor.orderId(), PAGE_SIZE};
        }
        var rows = db.query(sql + " ORDER BY next_check, order_id LIMIT ?",
                (rs, n) -> new Cursor(rs.getObject(1, LocalDateTime.class), rs.getString(2)), args);
        for (Cursor row : rows) {
            stream.publish(UUID.fromString(row.orderId()));
            cursor = row;
        }
        if (rows.size() < PAGE_SIZE) cursor = null;
    }
}
