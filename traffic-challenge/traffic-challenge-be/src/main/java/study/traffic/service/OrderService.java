package study.traffic.service;

import java.time.Duration;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.RejectedExecutionException;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import study.traffic.client.PaymentClient;
import study.traffic.client.PaymentClient.NextAction;
import study.traffic.client.PaymentClient.Outcome;
import study.traffic.config.PaymentPacer;
import study.traffic.config.TrafficProperties.PaymentSettings;
import study.traffic.domain.Order;
import study.traffic.domain.entity.OrderEntity;
import study.traffic.domain.enums.OrderStatus;
import study.traffic.exception.BusinessException;
import study.traffic.exception.enums.BusinessErrorCode;
import study.traffic.repository.OrderRepository;
import study.traffic.repository.PendingOrderWriter;

@Slf4j
@Service
public class OrderService {
    private final OrderRepository orders;
    private final PendingOrderWriter pendingOrders;
    private final PaymentClient payments;
    private final PaymentPacer pacer;
    private final PaymentSettings settings;
    private final ExecutorService paymentExecutor;

    private final Timer approvalLatency;
    private final Counter deferredCounter;
    private final Counter recoveryClaimedCounter;

    public OrderService(
            OrderRepository orders,
            PendingOrderWriter pendingOrders,
            PaymentClient payments,
            PaymentPacer pacer,
            PaymentSettings settings,
            @Qualifier("paymentVirtualExecutor") ExecutorService paymentExecutor,
            MeterRegistry registry) {
        this.orders = orders;
        this.pendingOrders = pendingOrders;
        this.payments = payments;
        this.pacer = pacer;
        this.settings = settings;
        this.paymentExecutor = paymentExecutor;

        this.approvalLatency = Timer.builder("traffic.order.approval")
                .description("Order receipt to payment ledger approval")
                .publishPercentileHistogram()
                .maximumExpectedValue(Duration.ofMinutes(20))
                .register(registry);
        this.deferredCounter = Counter.builder("traffic.payment.deferred")
                .description("Orders deferred to DB PENDING queue due to outbound rate/concurrency pacer")
                .register(registry);
        this.recoveryClaimedCounter = Counter.builder("traffic.recovery.claimed")
                .description("Pending orders claimed via FOR UPDATE SKIP LOCKED")
                .register(registry);
    }

    public Order order(UUID id) {
        return orders.findById(id)
                .map(OrderEntity::toOrder)
                .orElseThrow(() -> new BusinessException(BusinessErrorCode.ORDER_NOT_FOUND));
    }

    /**
     * Commits {@code PENDING} durably to MySQL first (preventing order loss on abrupt pod termination),
     * then dispatches external payment asynchronously on a virtual thread and returns {@code 200 PENDING} immediately.
     */
    public Order place(UUID id, long productId) {
        Order pending;
        try {
            pending = pendingOrders.create(id, productId, settings.initialLeaseSeconds());
        } catch (DataIntegrityViolationException duplicate) {
            Order existing = orders.findById(id)
                    .map(OrderEntity::toOrder)
                    .orElseThrow(() -> duplicate);
            if (existing.productId() != productId) {
                throw new BusinessException(BusinessErrorCode.ORDER_ID_CONFLICT);
            }
            return existing;
        }

        submitTask(() -> submitWithPacing(pending));
        return pending;
    }

    /**
     * Contention-free multi-pod recovery loop:
     * 1) Claims a non-overlapping batch via {@code FOR UPDATE SKIP LOCKED} in a short DB transaction
     * 2) Checks {@code GET /payments/{id}} first WITHOUT consuming rate-limiter tokens
     * 3) Resubmits {@code POST /payments} through {@link PaymentPacer} ONLY when ledger returns 404
     */
    @Scheduled(
            fixedDelayString = "${payment.reconciliation-interval-ms:1000}",
            initialDelayString = "${payment.reconciliation-interval-ms:1000}",
            scheduler = "orderRecoveryScheduler")
    public void recoverPending() {
        List<Order> claimed;
        try {
            claimed = pendingOrders.claimDueOrders(
                    settings.reconciliationBatchSize(),
                    settings.claimLeaseSeconds());
        } catch (Exception ex) {
            log.warn("Failed to claim due pending orders", ex);
            return;
        }
        if (claimed.isEmpty()) {
            return;
        }
        recoveryClaimedCounter.increment(claimed.size());
        for (Order order : claimed) {
            submitTask(() -> reconcileClaimedOrder(order));
        }
    }

    void submitWithPacing(Order order) {
        String id = order.orderId().toString();
        try (PaymentPacer.Permit permit = pacer.tryAcquire()) {
            if (permit == null) {
                deferredCounter.increment();
                orders.reschedulePending(id, settings.deferBackoffSeconds());
                return;
            }
            applyOutcome(order, payments.submit(order));
        } catch (Exception ex) {
            log.warn("Async payment submission failed for {}", id, ex);
            safeReschedule(id, settings.retryBackoffSeconds());
        }
    }

    void reconcileClaimedOrder(Order order) {
        String id = order.orderId().toString();
        try {
            Outcome lookup = payments.lookup(order);
            if (lookup.nextAction() == NextAction.COMPLETED) {
                completeOrder(order.orderId(), lookup);
                return;
            }
            if (lookup.nextAction() == NextAction.STILL_PENDING) {
                // Already queued/running in FastAPI; never re-POST, just extend check window
                orders.reschedulePending(id, settings.retryBackoffSeconds());
                return;
            }
            // MISSING_IN_LEDGER (404): submit POST only if outbound pacer has capacity
            submitWithPacing(order);
        } catch (Exception ex) {
            log.warn("Pending order reconciliation failed for {}", id, ex);
            safeReschedule(id, settings.retryBackoffSeconds());
        }
    }

    private void applyOutcome(Order order, Outcome outcome) {
        String id = order.orderId().toString();
        if (outcome.nextAction() == NextAction.COMPLETED) {
            completeOrder(order.orderId(), outcome);
        } else {
            orders.reschedulePending(id, settings.retryBackoffSeconds());
        }
    }

    private void completeOrder(UUID orderId, Outcome outcome) {
        if (outcome.status() == OrderStatus.PENDING) {
            orders.reschedulePending(orderId.toString(), settings.retryBackoffSeconds());
            return;
        }
        String id = orderId.toString();
        int updated = orders.completeOrder(id, outcome.status().name());
        if (updated == 1 && outcome.status() == OrderStatus.APPROVED && outcome.approvedAt() != null) {
            orders.receivedAt(id).ifPresent(received -> {
                Duration elapsed = Duration.between(received.toInstant(ZoneOffset.UTC), outcome.approvedAt());
                if (!elapsed.isNegative()) {
                    approvalLatency.record(elapsed);
                }
            });
        }
    }

    private void safeReschedule(String id, int delaySeconds) {
        try {
            orders.reschedulePending(id, delaySeconds);
        } catch (Exception ignored) {
            log.debug("Could not reschedule pending order {}", id);
        }
    }

    private void submitTask(Runnable task) {
        try {
            paymentExecutor.execute(task);
        } catch (RejectedExecutionException shuttingDown) {
            log.debug("Executor shutting down; pending order remains in DB for peer pod recovery");
        }
    }
}
