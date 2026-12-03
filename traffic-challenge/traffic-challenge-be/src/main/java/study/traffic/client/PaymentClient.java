package study.traffic.client;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import study.traffic.domain.Order;
import study.traffic.domain.enums.OrderStatus;

import java.util.UUID;
import java.util.function.Supplier;

@RequiredArgsConstructor
@Slf4j
@Component
public class PaymentClient {
    private record Charge(UUID paymentId, long amount) {}

    private record Result(UUID paymentId, OrderStatus status, Long amount, java.time.Instant approvedAt) {}
    public record Outcome(OrderStatus status, java.time.Instant approvedAt) {}

    private final RestClient http;

    public Outcome submit(Order order) {
        return confirmedStatus(order, () -> charge(order));
    }

    public Outcome reconcile(Order order) {
        return confirmedStatus(order, () -> findOrSubmit(order));
    }

    private Result findOrSubmit(Order order) {
        try {
            return http.get().uri("/payments/{paymentId}", order.orderId()).retrieve().body(Result.class);
        } catch (HttpClientErrorException.NotFound missing) {
            // The previous request may have been lost before receipt. Reuse its payment ID.
            return charge(order);
        }
    }

    private Result charge(Order order) {
        return http.post()
                .uri("/payments")
                .body(new Charge(order.orderId(), order.amount()))
                .retrieve()
                .body(Result.class);
    }

    private Outcome confirmedStatus(Order order, Supplier<Result> request) {
        try {
            var result = request.get();
            if (result != null
                    && order.orderId().equals(result.paymentId())
                    && result.amount() != null
                    && result.amount() == order.amount()
                    && result.status() != null) {
                return new Outcome(result.status(), result.approvedAt());
            }
            log.warn("Payment response did not match order {}", order.orderId());
        } catch (RestClientException uncertain) {
            log.debug("Payment result pending for {}", order.orderId(), uncertain);
        }
        return new Outcome(OrderStatus.PENDING, null);
    }
}
