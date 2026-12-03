package study.traffic.repository;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import study.traffic.domain.Order;
import study.traffic.domain.entity.OrderEntity;
import study.traffic.domain.entity.ProductEntity;
import study.traffic.exception.BusinessException;
import study.traffic.exception.enums.BusinessErrorCode;

import java.time.LocalDateTime;
import java.util.UUID;

@Repository
@RequiredArgsConstructor
public class PendingOrderWriter {
    private final EntityManager entities;

    @Transactional
    public Order create(UUID id, long productId) {
        var receivedAt = java.time.Instant.now();
        var product = entities.find(ProductEntity.class, productId, LockModeType.PESSIMISTIC_READ);
        if (product == null) {
            throw new BusinessException(BusinessErrorCode.PRODUCT_NOT_FOUND);
        }
        var now = entities.createQuery("select local datetime", LocalDateTime.class).getSingleResult();
        var order = OrderEntity.pending(id, productId, product.getPrice(), now.plusSeconds(45));
        // Client-assigned IDs must always attempt an insert so duplicate orders cannot be overwritten.
        entities.persist(order);
        entities.flush();
        entities.createNativeQuery("insert into order_receipts (order_id, received_at) values (:id, :receivedAt)")
                .setParameter("id", id.toString())
                .setParameter("receivedAt", LocalDateTime.ofInstant(receivedAt, java.time.ZoneOffset.UTC))
                .executeUpdate();
        return order.toOrder();
    }
}
