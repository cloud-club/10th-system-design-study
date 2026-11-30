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
            VALUES (:userId, :tabId, :productId, UTC_TIMESTAMP(6))
            ON DUPLICATE KEY UPDATE product_id = :productId, last_seen = UTC_TIMESTAMP(6)
            """, nativeQuery = true)
    void refresh(String userId, String tabId, Long productId);

    @Query("""
            select count(distinct s.id.userId) from PresenceEntity s
            where s.lastSeen > local datetime - 30 second
            """)
    long countActiveUsers();

    @Query("""
            select count(distinct s.id.userId) from PresenceEntity s
            where s.productId = :productId and s.lastSeen > local datetime - 30 second
            """)
    long countActiveUsersForProduct(long productId);
}
