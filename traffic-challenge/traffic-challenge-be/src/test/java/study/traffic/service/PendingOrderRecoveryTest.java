package study.traffic.service;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import study.traffic.client.PaymentStream;
import static org.mockito.Mockito.*;

class PendingOrderRecoveryTest {
    @Test void visitsAll65DueOrdersWithIdenticalTimestampsThenWraps() {
        try (var source = new SingleConnectionDataSource("jdbc:h2:mem:recovery;MODE=MySQL", true)) {
            var db = new JdbcTemplate(source);
            db.execute("CREATE TABLE orders(order_id CHAR(36) PRIMARY KEY, next_check TIMESTAMP(6), status VARCHAR(12))");
            for (int i = 65; i >= 1; i--) {
                db.update("INSERT INTO orders VALUES (?, TIMESTAMP '2020-01-01 00:00:00', 'PENDING')",
                        new UUID(0, i).toString());
            }
            var stream = mock(PaymentStream.class);
            var recovery = new PendingOrderRecovery(db, stream);
            var sequence = inOrder(stream);
            for (int batch = 0; batch < 3; batch++) {
                recovery.run();
                for (int i = batch * 32 + 1; i <= Math.min(65, (batch + 1) * 32); i++)
                    sequence.verify(stream).publish(new UUID(0, i));
            }
            verifyNoMoreInteractions(stream);
            recovery.run();
            verify(stream, times(2)).publish(new UUID(0, 1));
        }
    }
}
