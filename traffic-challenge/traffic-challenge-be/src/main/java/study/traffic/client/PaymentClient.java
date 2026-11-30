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

    private record Result(UUID paymentId, OrderStatus status, Long amount) {}

    private final RestClient http;

    public OrderStatus submit(Order order) {
        return confirmedStatus(order, () -> charge(order));
    }

    public OrderStatus reconcile(Order order) {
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

    private OrderStatus confirmedStatus(Order order, Supplier<Result> request) {
        try {
            var result = request.get();
            if (result != null
                    && order.orderId().equals(result.paymentId())
                    && result.amount() != null
                    && result.amount() == order.amount()
                    && result.status() != null) {
                return result.status();
            }
            log.warn("Payment response did not match order {}", order.orderId());
        } catch (RestClientException uncertain) {
            log.debug("Payment result pending for {}", order.orderId(), uncertain);
        }
        return OrderStatus.PENDING;
    }
}
