package study.traffic.repository;

import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Transactional;
import study.traffic.domain.entity.OrderEntity;
import study.traffic.domain.enums.OrderStatus;

public interface OrderRepository extends JpaRepository<OrderEntity, UUID> {
    @Query(value = "SELECT received_at FROM order_receipts WHERE order_id = :id", nativeQuery = true)
    Optional<LocalDateTime> receivedAt(String id);

    long countByStatus(OrderStatus status);

    /**
     * Transitions an order out of {@code PENDING} into a terminal state ({@code APPROVED} or {@code FAILED}).
     * Returns {@code 1} only for the first caller that completes the transition.
     */
    @Transactional
    @Modifying
    @Query(value = """
            UPDATE orders
            SET status = :status, next_check = UTC_TIMESTAMP(6)
            WHERE order_id = :id AND status = 'PENDING'
            """, nativeQuery = true)
    int completeOrder(String id, String status);

    /**
     * Reschedules {@code next_check} for an order that remains {@code PENDING}
     * (e.g., 429 backoff, rate-limiter deferral, or still pending in external ledger).
     */
    @Transactional
    @Modifying
    @Query(value = """
            UPDATE orders
            SET next_check = UTC_TIMESTAMP(6) + INTERVAL :delaySeconds SECOND
            WHERE order_id = :id AND status = 'PENDING'
            """, nativeQuery = true)
    int reschedulePending(String id, int delaySeconds);
}
