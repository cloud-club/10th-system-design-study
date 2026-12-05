package study.traffic.service;

import study.traffic.client.PaymentStream;
import study.traffic.exception.BusinessException;
import study.traffic.exception.enums.BusinessErrorCode;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import study.traffic.domain.Order;
import study.traffic.domain.entity.OrderEntity;
import study.traffic.repository.OrderRepository;
import study.traffic.repository.PendingOrderWriter;

import java.util.UUID;

@Service
public class OrderService {
    private final OrderRepository orders;
    private final PendingOrderWriter pendingOrders;
    private final PaymentStream stream;

    public OrderService(OrderRepository orders, PendingOrderWriter pendingOrders, PaymentStream stream) {
        this.orders = orders;
        this.pendingOrders = pendingOrders;
        this.stream = stream;
    }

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
        stream.publishAfterCommit(id);
        return pending;
    }

}
