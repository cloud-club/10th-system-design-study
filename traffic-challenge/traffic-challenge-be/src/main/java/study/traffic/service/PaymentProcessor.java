package study.traffic.service;

import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.stereotype.Service;
import study.traffic.client.PaymentClient;
import study.traffic.repository.PaymentLeaseStore;
import study.traffic.domain.enums.OrderStatus;
import study.traffic.repository.OrderRepository;

@Service
public class PaymentProcessor {
    public enum Result { COMPLETED, ALREADY_COMPLETED, RETRY }

    private final OrderRepository orders;
    private final PaymentClient payments;
    private final PaymentLeaseStore leases;
    private final Timer approvalLatency;

    public PaymentProcessor(OrderRepository orders, PaymentClient payments, PaymentLeaseStore leases, MeterRegistry registry) {
        this.orders = orders;
        this.leases = leases;
        this.payments = payments;
        this.approvalLatency = Timer.builder("traffic.order.approval")
                .description("Order receipt to payment ledger approval")
                .publishPercentileHistogram()
                .maximumExpectedValue(Duration.ofMinutes(20))
                .register(registry);
    }

    private Result applyOutcome(UUID id, PaymentLeaseStore.Claim claim, PaymentClient.Outcome outcome) {
        int updated = leases.finish(id, claim.until(), outcome.status());
        if (updated == 1 && outcome.status() == OrderStatus.APPROVED && outcome.approvedAt() != null) {
            orders.receivedAt(id.toString()).ifPresent(received ->
                    approvalLatency.record(Duration.between(received.toInstant(ZoneOffset.UTC), outcome.approvedAt())));
        }
        if (outcome.status() == OrderStatus.PENDING) return Result.RETRY;
        return updated == 1 ? Result.COMPLETED : Result.RETRY;
    }

    public Result process(UUID id) {
        var claim = leases.claim(id);
        if (claim == null) {
            return orders.findById(id)
                    .filter(entity -> entity.toOrder().status() != OrderStatus.PENDING)
                    .map(entity -> Result.ALREADY_COMPLETED)
                    .orElse(Result.RETRY);
        }
        var outcome = claim.first() ? payments.submit(claim.order()) : payments.reconcile(claim.order());
        return applyOutcome(id, claim, outcome);
    }
}
