package study.traffic.config;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Locale;

import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Ensures new composite/covering indexes exist on an already-provisioned MySQL PVC
 * where {@code CREATE TABLE IF NOT EXISTS} in {@code schema.sql} is a no-op.
 *
 * <p>All lock acquisition, metadata inspection, online DDL ({@code ALGORITHM=INPLACE, LOCK=NONE}),
 * and lock release run on a single physical JDBC {@link Connection} to prevent HikariCP session leaks.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DatabaseIndexInitializer {
    private static final String MIGRATION_LOCK = "traffic_schema_migration";
    private static final int LOCK_TIMEOUT_SECONDS = 30;

    private record IndexSpec(String table, String name, String columns) {}

    private static final List<IndexSpec> REQUIRED_INDEXES = List.of(
            new IndexSpec("orders", "idx_orders_status_product_amount", "(status, product_id, amount)"),
            new IndexSpec("presence_sessions", "idx_presence_last_seen_user", "(last_seen, user_id)"),
            new IndexSpec("presence_sessions", "idx_presence_product_last_seen_user", "(product_id, last_seen, user_id)")
    );

    private final JdbcTemplate jdbc;

    @PostConstruct
    public void ensureIndexes() {
        jdbc.execute((ConnectionCallback<Void>) connection -> {
            if (!isMySql(connection)) {
                return null;
            }
            boolean locked = acquireLock(connection);
            if (!locked) {
                log.warn("Could not acquire MySQL advisory lock '{}' within {}s; skipping index check",
                        MIGRATION_LOCK, LOCK_TIMEOUT_SECONDS);
                return null;
            }
            try {
                for (IndexSpec spec : REQUIRED_INDEXES) {
                    if (!indexExists(connection, spec.table(), spec.name())) {
                        createOnlineIndex(connection, spec);
                    }
                }
            } finally {
                releaseLock(connection);
            }
            return null;
        });
    }

    private boolean isMySql(Connection connection) throws SQLException {
        String product = connection.getMetaData().getDatabaseProductName();
        return product != null && product.toLowerCase(Locale.ROOT).contains("mysql");
    }

    private boolean acquireLock(Connection connection) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement("SELECT GET_LOCK(?, ?)")) {
            ps.setString(1, MIGRATION_LOCK);
            ps.setInt(2, LOCK_TIMEOUT_SECONDS);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getInt(1) == 1;
            }
        }
    }

    private void releaseLock(Connection connection) {
        try (PreparedStatement ps = connection.prepareStatement("SELECT RELEASE_LOCK(?)")) {
            ps.setString(1, MIGRATION_LOCK);
            ps.executeQuery();
        } catch (SQLException ex) {
            log.warn("Failed to release MySQL advisory lock '{}'", MIGRATION_LOCK, ex);
        }
    }

    private boolean indexExists(Connection connection, String table, String indexName) throws SQLException {
        String sql = """
                SELECT 1
                FROM information_schema.statistics
                WHERE table_schema = DATABASE()
                  AND table_name = ?
                  AND index_name = ?
                LIMIT 1
                """;
        try (PreparedStatement ps = connection.prepareStatement(sql)) {
            ps.setString(1, table);
            ps.setString(2, indexName);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private void createOnlineIndex(Connection connection, IndexSpec spec) throws SQLException {
        String ddl = "ALTER TABLE " + spec.table()
                + " ADD INDEX " + spec.name() + " " + spec.columns()
                + ", ALGORITHM=INPLACE, LOCK=NONE";
        try (Statement stmt = connection.createStatement()) {
            stmt.execute(ddl);
            log.info("Created online index {}.{}", spec.table(), spec.name());
        } catch (SQLException ex) {
            // 1061 = ER_DUP_KEYNAME (if created concurrently before lock check)
            if (ex.getErrorCode() == 1061) {
                log.info("Index {}.{} already exists", spec.table(), spec.name());
                return;
            }
            throw ex;
        }
    }
}
