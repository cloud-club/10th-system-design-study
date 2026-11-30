package study.traffic.service;

import lombok.RequiredArgsConstructor;
import study.traffic.exception.BusinessException;
import study.traffic.exception.enums.BusinessErrorCode;

import org.springframework.data.domain.Limit;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import study.traffic.client.PaymentClient;
import study.traffic.domain.Order;
import study.traffic.domain.entity.OrderEntity;
import study.traffic.repository.OrderRepository;
import study.traffic.repository.PendingOrderWriter;

import java.util.UUID;

@Service
@RequiredArgsConstructor
public class OrderService {
    private final OrderRepository orders;
    private final PendingOrderWriter pendingOrders;
    private final PaymentClient payments;

    public Order order(UUID id) {
        return orders.findById(id)
                .map(OrderEntity::toOrder)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.ORDER_NOT_FOUND));
    }

    public Order place(UUID id, long productId) {
        // Persist PENDING before sending the payment so another replica can resume after a crash.
        Order pending;
        try {
            pending = pendingOrders.create(id, productId);
        } catch (DataIntegrityViolationException duplicate) {
            var existing = orders.findById(id).map(OrderEntity::toOrder).orElseThrow(() -> duplicate);
            if (existing.productId() != productId) {
                throw new BusinessException(BusinessErrorCode.ORDER_ID_CONFLICT);
            }
            return existing;
        }
        orders.updatePending(id, payments.submit(pending));
        return order(id);
    }

    @Scheduled(fixedDelayString = "${payment.reconciliation-interval-ms:1000}")
    void recoverPending() {
        for (UUID id : orders.dueForReconciliation(Limit.of(32))) {
            if (orders.claimPendingOrder(id) == 1) {
                orders.updatePending(id, payments.reconcile(order(id)));
            }
        }
    }
}
