package study.traffic.repository;

import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.domain.Limit;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;
import study.traffic.domain.entity.OrderEntity;
import study.traffic.domain.enums.OrderStatus;

import java.util.List;
import java.util.UUID;

public interface OrderRepository extends JpaRepository<OrderEntity, UUID> {
    @Query(value = "select received_at from order_receipts where order_id = :id", nativeQuery = true)
    java.util.Optional<java.time.LocalDateTime> receivedAt(String id);

    long countByStatus(OrderStatus status);

    @Query("""
            select o.orderId from OrderEntity o
            where o.status = PENDING and o.nextCheck <= local datetime
            order by o.nextCheck, o.orderId
            """)
    List<UUID> dueForReconciliation(Limit limit);

    @Transactional
    @Modifying
    @Query("""
            update OrderEntity o set o.nextCheck = local datetime + 45 second
            where o.orderId = :id and o.status = PENDING and o.nextCheck <= local datetime
            """)
    int claimPendingOrder(UUID id);

    @Transactional
    @Modifying
    @Query("""
            update OrderEntity o set o.status = :status, o.nextCheck = local datetime + 2 second
            where o.orderId = :id and o.status = PENDING
            """)
    int updatePending(UUID id, OrderStatus status);
}
