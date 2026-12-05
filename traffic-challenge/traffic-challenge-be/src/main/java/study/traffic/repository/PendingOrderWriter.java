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

    @org.springframework.beans.factory.annotation.Value("${traffic.async.enabled:false}")
    private boolean asynchronous;

    @org.springframework.beans.factory.annotation.Value("${traffic.async.max-pending:1000}")
    private int maxPending;

    @Transactional
    public Order create(UUID id, long productId) {
        if (asynchronous) {
            entities.createNativeQuery("select id from payment_admission where id = 1 for update").getSingleResult();
            var existing = entities.find(OrderEntity.class, id);
            if (existing != null) {
                if (existing.toOrder().productId() != productId) throw new BusinessException(BusinessErrorCode.ORDER_ID_CONFLICT);
                return existing.toOrder();
            }
            long pending = entities.createQuery("select count(o) from OrderEntity o where o.status = PENDING", Long.class).getSingleResult();
            if (pending >= maxPending) throw new BusinessException(BusinessErrorCode.ORDER_CAPACITY_EXCEEDED);
        }
        var receivedAt = java.time.Instant.now();
        var product = entities.find(ProductEntity.class, productId, LockModeType.PESSIMISTIC_READ);
        if (product == null) {
            throw new BusinessException(BusinessErrorCode.PRODUCT_NOT_FOUND);
        }
        var now = entities.createQuery("select local datetime", LocalDateTime.class).getSingleResult();
        var order = OrderEntity.pending(id, productId, product.getPrice(), asynchronous ? now : now.plusSeconds(45));
        // Client-assigned IDs must always attempt an insert so duplicate orders cannot be overwritten.
        entities.persist(order);
        entities.flush();
        entities.createNativeQuery("insert into order_receipts (order_id, received_at) values (:id, :receivedAt)")
                .setParameter("id", id.toString())
                .setParameter("receivedAt", LocalDateTime.ofInstant(receivedAt, java.time.ZoneOffset.UTC))
                .executeUpdate();
        if (asynchronous) {
            entities.createNativeQuery("insert into payment_jobs (order_id) values (:id)")
                    .setParameter("id", id.toString()).executeUpdate();
        }
        return order.toOrder();
    }
}
