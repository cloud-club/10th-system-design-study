package study.traffic.service;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;

import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import study.traffic.config.TrafficProperties.PresenceSettings;
import study.traffic.domain.Heartbeat;
import study.traffic.domain.PresenceCount;
import study.traffic.exception.BusinessException;
import study.traffic.exception.enums.BusinessErrorCode;
import study.traffic.repository.PresenceRepository;

@Slf4j
@Service
@RequiredArgsConstructor
public class PresenceService {
    private static final String CLEANUP_LOCK = "presence_cleanup";
    private static final String BATCH_UPSERT_SQL = """
            INSERT INTO presence_sessions (user_id, tab_id, product_id, last_seen)
            VALUES (?, ?, ?, UTC_TIMESTAMP(6)) AS incoming
            ON DUPLICATE KEY UPDATE product_id = incoming.product_id, last_seen = incoming.last_seen
            """;

    private record TabKey(String userId, String tabId) {}

    private record BufferedHeartbeat(String userId, String tabId, Long productId) {}

    private final PresenceRepository sessions;
    private final StoreReadSnapshotService snapshots;
    private final PresenceSettings settings;
    private final JdbcTemplate jdbc;
    private final TransactionTemplate transactions;

    private final ConcurrentHashMap<TabKey, BufferedHeartbeat> writeBuffer = new ConcurrentHashMap<>();

    public void heartbeat(Heartbeat heartbeat) {
        if (heartbeat.userId() == null || heartbeat.tabId() == null) {
            throw new BusinessException(BusinessErrorCode.MISSING_PRESENCE_IDS);
        }
        Long productId = heartbeat.productId();
        if (productId != null && !snapshots.hasProduct(productId)) {
            throw new BusinessException(BusinessErrorCode.INVALID_PRESENCE_PRODUCT);
        }

        String userId = heartbeat.userId().toString();
        String tabId = heartbeat.tabId().toString();
        if (!settings.writeBatchEnabled()) {
            upsertDirect(userId, tabId, productId);
            return;
        }

        writeBuffer.put(new TabKey(userId, tabId), new BufferedHeartbeat(userId, tabId, productId));
        if (writeBuffer.size() >= settings.writeBatchMaxSize() * 4) {
            flushBufferedHeartbeats();
        }
    }

    public PresenceCount countActiveUsers() {
        return snapshots.activeUsers();
    }

    public PresenceCount countActiveUsersForProduct(long id) {
        if (!snapshots.hasProduct(id)) {
            throw new BusinessException(BusinessErrorCode.PRODUCT_NOT_FOUND);
        }
        return snapshots.activeUsersForProduct(id);
    }

    @Scheduled(
            fixedDelayString = "${store.presence.write-batch-interval-ms:250}",
            initialDelayString = "${store.presence.write-batch-interval-ms:250}",
            scheduler = "presenceFlushScheduler")
    public void scheduledFlush() {
        try {
            flushBufferedHeartbeats();
        } catch (Exception ex) {
            log.warn("Buffered heartbeat flush failed", ex);
        }
    }

    @PreDestroy
    public void flushOnShutdown() {
        try {
            flushBufferedHeartbeats();
        } catch (Exception ex) {
            log.debug("Final heartbeat flush skipped on shutdown", ex);
        }
    }

    public void flushBufferedHeartbeats() {
        if (writeBuffer.isEmpty()) {
            return;
        }
        int limit = Math.max(1, settings.writeBatchMaxSize());
        List<BufferedHeartbeat> batch = new ArrayList<>(Math.min(writeBuffer.size(), limit));
        for (var entry : writeBuffer.entrySet()) {
            if (batch.size() >= limit) {
                break;
            }
            if (writeBuffer.remove(entry.getKey(), entry.getValue())) {
                batch.add(entry.getValue());
            }
        }
        if (batch.isEmpty()) {
            return;
        }
        transactions.executeWithoutResult(status ->
                jdbc.batchUpdate(BATCH_UPSERT_SQL, batch, batch.size(), (ps, item) -> {
                    ps.setString(1, item.userId());
                    ps.setString(2, item.tabId());
                    if (item.productId() == null) {
                        ps.setNull(3, Types.BIGINT);
                    } else {
                        ps.setLong(3, item.productId());
                    }
                }));
    }

    /**
     * Single-pod coordinated cleanup using a single physical JDBC {@link Connection}
     * so {@code GET_LOCK(..., 0)}, {@code DELETE}, and {@code RELEASE_LOCK} share the same session.
     * Prevents multi-pod InnoDB next-key/gap-lock deadlocks on {@code idx_presence_last_seen_user}.
     */
    @Scheduled(
            fixedDelayString = "${store.presence.cleanup-interval-ms:10000}",
            initialDelayString = "${store.presence.cleanup-interval-ms:10000}",
            scheduler = "presenceFlushScheduler")
    public void cleanupExpiredSessions() {
        try {
            jdbc.execute((ConnectionCallback<Void>) connection -> {
                if (!isMySql(connection)) {
                    return null;
                }
                if (!tryAcquireCleanupLock(connection)) {
                    return null;
                }
                try (PreparedStatement delete = connection.prepareStatement("""
                        DELETE FROM presence_sessions
                        WHERE last_seen < UTC_TIMESTAMP(6) - INTERVAL 60 SECOND
                        LIMIT ?
                        """)) {
                    delete.setInt(1, Math.max(100, settings.cleanupBatchSize()));
                    delete.executeUpdate();
                } finally {
                    releaseCleanupLock(connection);
                }
                return null;
            });
        } catch (Exception ex) {
            log.warn("Expired presence session cleanup failed", ex);
        }
    }

    private void upsertDirect(String userId, String tabId, Long productId) {
        try {
            sessions.refresh(userId, tabId, productId);
        } catch (DataIntegrityViolationException ex) {
            throw new BusinessException(BusinessErrorCode.INVALID_PRESENCE_PRODUCT);
        }
    }

    private boolean isMySql(Connection connection) throws SQLException {
        String product = connection.getMetaData().getDatabaseProductName();
        return product != null && product.toLowerCase(Locale.ROOT).contains("mysql");
    }

    private boolean tryAcquireCleanupLock(Connection connection) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement("SELECT GET_LOCK(?, 0)")) {
            ps.setString(1, CLEANUP_LOCK);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getInt(1) == 1;
            }
        }
    }

    private void releaseCleanupLock(Connection connection) {
        try (PreparedStatement ps = connection.prepareStatement("SELECT RELEASE_LOCK(?)")) {
            ps.setString(1, CLEANUP_LOCK);
            ps.executeQuery();
        } catch (SQLException ex) {
            log.debug("Failed to release MySQL advisory lock '{}'", CLEANUP_LOCK, ex);
        }
    }
}
