package study.traffic.service;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import study.traffic.domain.enums.OrderStatus;
import java.time.Duration;
import java.time.ZoneOffset;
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
public class OrderService {
    private final OrderRepository orders;
    private final PendingOrderWriter pendingOrders;
    private final PaymentClient payments;

    @org.springframework.beans.factory.annotation.Value("${traffic.async.enabled:false}")
    private boolean asynchronous;

    private final Timer approvalLatency;
    private final Timer stateReflectionLatency;

    public OrderService(OrderRepository orders, PendingOrderWriter pendingOrders, PaymentClient payments, MeterRegistry registry) {
        this.orders = orders;
        this.pendingOrders = pendingOrders;
        this.payments = payments;
        this.stateReflectionLatency = Timer.builder("traffic.order.state.reflection")
                .description("External ledger approval to committed local APPROVED state")
                .publishPercentileHistogram().register(registry);
        this.approvalLatency = Timer.builder("traffic.order.approval")
                .description("Order receipt to payment ledger approval")
                .publishPercentileHistogram()
                .maximumExpectedValue(Duration.ofMinutes(20))
                .register(registry);
    }

    public void applyOutcome(UUID id, PaymentClient.Outcome outcome) {
        int updated = orders.updatePending(id, outcome.status());
        if (updated == 1 && outcome.status() == OrderStatus.APPROVED && outcome.approvedAt() != null) {
            Runnable recordReflection = () -> {
                Duration delay = Duration.between(outcome.approvedAt(), java.time.Instant.now());
                if (!delay.isNegative()) stateReflectionLatency.record(delay);
            };
            if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive()) {
                org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override public void afterCommit() { recordReflection.run(); }
                    });
            } else {
                recordReflection.run();
            }
            orders.receivedAt(id.toString()).ifPresent(received ->
                    approvalLatency.record(Duration.between(received.toInstant(ZoneOffset.UTC), outcome.approvedAt())));
        }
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
        if (asynchronous) return pending;
        applyOutcome(id, payments.submit(pending));
        return order(id);
    }

    @Scheduled(fixedDelayString = "${payment.reconciliation-interval-ms:1000}")
    void recoverPending() {
        if (asynchronous) return;
        for (UUID id : orders.dueForReconciliation(Limit.of(32))) {
            if (orders.claimPendingOrder(id) == 1) {
                applyOutcome(id, payments.reconcile(order(id)));
            }
        }
    }
}
