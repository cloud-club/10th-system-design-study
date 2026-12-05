package study.traffic.repository;

import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.JpaRepository;
import study.traffic.domain.entity.OrderEntity;
import study.traffic.domain.enums.OrderStatus;

import java.util.UUID;

public interface OrderRepository extends JpaRepository<OrderEntity, UUID> {
    @Query(value = "select received_at from order_receipts where order_id = :id", nativeQuery = true)
    java.util.Optional<java.time.LocalDateTime> receivedAt(String id);

    long countByStatus(OrderStatus status);

}
