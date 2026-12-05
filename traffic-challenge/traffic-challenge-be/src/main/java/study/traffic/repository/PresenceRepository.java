package study.traffic.repository;

import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.transaction.annotation.Transactional;
import study.traffic.domain.entity.PresenceEntity;
import study.traffic.domain.entity.PresenceId;

public interface PresenceRepository extends Repository<PresenceEntity, PresenceId> {
    @Transactional
    @Modifying
    @Query(value = """
            INSERT INTO presence_sessions (user_id, tab_id, product_id, last_seen)
            VALUES (:userId, :tabId, :productId, UTC_TIMESTAMP(6)) AS incoming
            ON DUPLICATE KEY UPDATE product_id = incoming.product_id, last_seen = incoming.last_seen
            """, nativeQuery = true)
    void refresh(String userId, String tabId, Long productId);

    @Query(value = """
            SELECT COUNT(DISTINCT user_id) FROM presence_sessions
            WHERE last_seen > UTC_TIMESTAMP(6) - INTERVAL 30 SECOND
            """, nativeQuery = true)
    long countActiveUsers();

    @Query(value = """
            SELECT COUNT(DISTINCT user_id) FROM presence_sessions
            WHERE product_id = :productId AND last_seen > UTC_TIMESTAMP(6) - INTERVAL 30 SECOND
            """, nativeQuery = true)
    long countActiveUsersForProduct(long productId);
}
