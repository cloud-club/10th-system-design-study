package study.traffic.service;

import lombok.RequiredArgsConstructor;
import study.traffic.exception.BusinessException;
import study.traffic.exception.enums.BusinessErrorCode;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import study.traffic.client.PaymentClient;
import study.traffic.domain.Order;
import study.traffic.repository.OrderRepository;

import java.util.UUID;

@Service
@RequiredArgsConstructor
public class OrderService {
    private final OrderRepository orders;
    private final PaymentClient payments;

    public Order order(UUID id) {
        return orders.find(id).orElseThrow(() -> new BusinessException(BusinessErrorCode.ORDER_NOT_FOUND));
    }

    public Order place(UUID id, long productId) {
        // Persist PENDING before sending the payment so another replica can resume after a crash.
        try {
            if (!orders.insertFromProduct(id, productId)) {
                throw new BusinessException(BusinessErrorCode.PRODUCT_NOT_FOUND);
            }
        } catch (DuplicateKeyException duplicate) {
            var existing = order(id);
            if (existing.productId() != productId) {
                throw new BusinessException(BusinessErrorCode.ORDER_ID_CONFLICT);
            }
            return existing;
        }
        orders.updatePending(id, payments.submit(order(id)));
        return order(id);
    }

    @Scheduled(fixedDelayString = "${payment.reconciliation-interval-ms:1000}")
    void recoverPending() {
        for (UUID id : orders.dueForReconciliation()) {
            if (orders.claim(id)) {
                orders.updatePending(id, payments.reconcile(order(id)));
            }
        }
    }
}
