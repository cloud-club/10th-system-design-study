package study.traffic.repository;

import lombok.RequiredArgsConstructor;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import study.traffic.domain.Heartbeat;

import java.sql.Types;

@Repository
@RequiredArgsConstructor
public class PresenceRepository {
    private static final String ACTIVE_USERS =
            """
            SELECT COUNT(DISTINCT user_id) FROM presence_sessions
            WHERE last_seen > UTC_TIMESTAMP(6) - INTERVAL 30 SECOND
            """;

    private final JdbcClient db;

    public void refresh(Heartbeat heartbeat) {
        db.sql(
                        """
                        INSERT INTO presence_sessions (user_id, tab_id, product_id, last_seen)
                        VALUES (:user, :tab, :product, UTC_TIMESTAMP(6))
                        ON DUPLICATE KEY UPDATE product_id = :product, last_seen = UTC_TIMESTAMP(6)
                        """)
                .param("user", heartbeat.userId().toString())
                .param("tab", heartbeat.tabId().toString())
                .param("product", heartbeat.productId(), Types.BIGINT)
                .update();
    }

    public long countActiveUsers() {
        return db.sql(ACTIVE_USERS).query(Long.class).single();
    }

    public long countActiveUsersForProduct(long productId) {
        return db.sql(ACTIVE_USERS + " AND product_id = ?")
                .param(productId)
                .query(Long.class)
                .single();
    }
}
