package study.traffic.client;

import java.net.SocketTimeoutException;
import java.time.Instant;
import java.util.UUID;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import study.traffic.domain.Order;
import study.traffic.domain.enums.OrderStatus;

@RequiredArgsConstructor
@Slf4j
@Component
public class PaymentClient {
    private record Charge(UUID paymentId, long amount) {}

    private record Result(UUID paymentId, OrderStatus status, Long amount, Instant approvedAt) {}

    public enum NextAction {
        COMPLETED,
        RATE_LIMITED,
        STILL_PENDING,
        MISSING_IN_LEDGER
    }

    public record Outcome(OrderStatus status, Instant approvedAt, NextAction nextAction) {
        public Outcome(OrderStatus status, Instant approvedAt) {
            this(status, approvedAt,
                    status == OrderStatus.PENDING ? NextAction.STILL_PENDING : NextAction.COMPLETED);
        }
    }

    private final RestClient http;

    /**
     * Submits {@code POST /payments}.
     * <ul>
     *   <li>On HTTP 504 or read timeout: immediately checks {@code GET /payments/{paymentId}} once.</li>
     *   <li>On stale-socket I/O reset (non-timeout {@link ResourceAccessException}): checks ledger first,
     *       and if not yet registered ({@code 404}), retries {@code POST /payments} once immediately on a fresh
     *       connection so approval P95 does not pay a 2–3s scheduler delay.</li>
     * </ul>
     */
    public Outcome submit(Order order) {
        return submitInternal(order, true);
    }

    private Outcome submitInternal(Order order, boolean retryOnSocketReset) {
        try {
            return verifyResult(order, charge(order));
        } catch (HttpClientErrorException.TooManyRequests rateLimited) {
            log.debug("Payment queue full (429) for {}", order.orderId());
            return new Outcome(OrderStatus.PENDING, null, NextAction.RATE_LIMITED);
        } catch (HttpServerErrorException.GatewayTimeout deadlineExpired) {
            log.debug("Payment returned 504 for {}; verifying authoritative ledger state", order.orderId());
            return lookup(order);
        } catch (ResourceAccessException ioFailure) {
            Outcome checked = lookup(order);
            if (retryOnSocketReset
                    && !isReadTimeout(ioFailure)
                    && checked.nextAction() == NextAction.MISSING_IN_LEDGER) {
                log.debug("Retrying POST /payments once immediately after socket reset for {}", order.orderId());
                return submitInternal(order, false);
            }
            return checked;
        } catch (RestClientException uncertain) {
            log.debug("Payment submission uncertain for {}", order.orderId(), uncertain);
            return new Outcome(OrderStatus.PENDING, null, NextAction.STILL_PENDING);
        }
    }

    /**
     * Queries {@code GET /payments/{paymentId}} without consuming FastAPI {@code starts_per_second}.
     */
    public Outcome lookup(Order order) {
        try {
            Result result = http.get()
                    .uri("/payments/{paymentId}", order.orderId())
                    .retrieve()
                    .body(Result.class);
            return verifyResult(order, result);
        } catch (HttpClientErrorException.NotFound missing) {
            return new Outcome(OrderStatus.PENDING, null, NextAction.MISSING_IN_LEDGER);
        } catch (RestClientException uncertain) {
            log.debug("Payment lookup uncertain for {}", order.orderId(), uncertain);
            return new Outcome(OrderStatus.PENDING, null, NextAction.STILL_PENDING);
        }
    }

    /**
     * Looks up existing payment first; resubmits with the original payment ID only if missing (404).
     */
    public Outcome reconcile(Order order) {
        Outcome checked = lookup(order);
        if (checked.nextAction() == NextAction.MISSING_IN_LEDGER) {
            return submit(order);
        }
        return checked;
    }

    private Result charge(Order order) {
        return http.post()
                .uri("/payments")
                .body(new Charge(order.orderId(), order.amount()))
                .retrieve()
                .body(Result.class);
    }

    private Outcome verifyResult(Order order, Result result) {
        if (result != null
                && order.orderId().equals(result.paymentId())
                && result.amount() != null
                && result.amount() == order.amount()
                && result.status() != null) {
            NextAction action = result.status() == OrderStatus.PENDING
                    ? NextAction.STILL_PENDING
                    : NextAction.COMPLETED;
            return new Outcome(result.status(), result.approvedAt(), action);
        }
        log.warn("Payment response did not match order {}", order.orderId());
        return new Outcome(OrderStatus.PENDING, null, NextAction.STILL_PENDING);
    }

    private boolean isReadTimeout(Throwable error) {
        Throwable cursor = error;
        while (cursor != null) {
            if (cursor instanceof SocketTimeoutException) {
                return true;
            }
            cursor = cursor.getCause();
        }
        return false;
    }
}
