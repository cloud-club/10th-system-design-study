package study.traffic.service;

import java.util.UUID;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import study.traffic.client.PaymentClient;
import study.traffic.model.Order;
import study.traffic.repository.OrderRepository;

@Service
public class OrderService {
    private final OrderRepository orders;
    private final PaymentClient payments;

    public OrderService(OrderRepository orders, PaymentClient payments) {
        this.orders = orders;
        this.payments = payments;
    }

    public Order order(UUID id) {
        return orders.find(id).orElseThrow(() -> StoreException.notFound("주문을 찾을 수 없습니다."));
    }

    public Order place(UUID id, long productId) {
        // Persist PENDING before sending the payment so another replica can resume after a crash.
        try {
            if (!orders.insertFromProduct(id, productId)) {
                throw StoreException.notFound("상품을 찾을 수 없습니다.");
            }
        } catch (DuplicateKeyException duplicate) {
            var existing = order(id);
            if (existing.productId() != productId) {
                throw StoreException.conflict("이미 다른 상품에 사용한 주문 번호입니다.");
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
