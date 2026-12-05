package study.traffic.client;

import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import study.traffic.client.PaymentClient.NextAction;
import study.traffic.domain.Order;
import study.traffic.domain.enums.OrderStatus;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class PaymentClientTest {
    private final Order order = new Order(UUID.randomUUID(), OrderStatus.PENDING, 89000, 1);
    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    private final PaymentClient payments = new PaymentClient(builder.build());

    @Test
    void missingPaymentIsResubmittedWithOriginalIdAndAmount() {
        server.expect(once(), requestTo("/payments/" + order.orderId())).andExpect(method(HttpMethod.GET))
                .andRespond(withStatus(HttpStatus.NOT_FOUND));
        server.expect(once(), requestTo("/payments")).andExpect(method(HttpMethod.POST))
                .andExpect(content().json("""
                        {"paymentId":"%s","amount":89000}
                        """.formatted(order.orderId())))
                .andRespond(withSuccess(approvedJson(89000), MediaType.APPLICATION_JSON));

        var outcome = payments.reconcile(order);
        assertEquals(OrderStatus.APPROVED, outcome.status());
        assertEquals(NextAction.COMPLETED, outcome.nextAction());
        assertEquals(Instant.parse("2026-12-01T00:00:00Z"), outcome.approvedAt());
        server.verify();
    }

    @Test
    void mismatchedAmountLeavesOrderPending() {
        server.expect(requestTo("/payments/" + order.orderId()))
                .andRespond(withSuccess(approvedJson(1), MediaType.APPLICATION_JSON));

        var outcome = payments.reconcile(order);
        assertEquals(OrderStatus.PENDING, outcome.status());
        assertEquals(NextAction.STILL_PENDING, outcome.nextAction());
        server.verify();
    }

    @Test
    void gatewayTimeout504ImmediatelyVerifiesLedgerAndConfirmsFailed() {
        server.expect(once(), requestTo("/payments")).andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatus.GATEWAY_TIMEOUT));
        server.expect(once(), requestTo("/payments/" + order.orderId())).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {"paymentId":"%s","status":"FAILED","amount":89000}
                        """.formatted(order.orderId()), MediaType.APPLICATION_JSON));

        var outcome = payments.submit(order);
        assertEquals(OrderStatus.FAILED, outcome.status());
        assertEquals(NextAction.COMPLETED, outcome.nextAction());
        assertNull(outcome.approvedAt());
        server.verify();
    }

    @Test
    void gatewayTimeout504PreservesBoundaryApprovalInLedger() {
        server.expect(once(), requestTo("/payments")).andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatus.GATEWAY_TIMEOUT));
        server.expect(once(), requestTo("/payments/" + order.orderId())).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(approvedJson(89000), MediaType.APPLICATION_JSON));

        var outcome = payments.submit(order);
        assertEquals(OrderStatus.APPROVED, outcome.status());
        assertEquals(NextAction.COMPLETED, outcome.nextAction());
        server.verify();
    }

    @Test
    void tooManyRequests429MarksRateLimitedAction() {
        server.expect(once(), requestTo("/payments")).andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));

        var outcome = payments.submit(order);
        assertEquals(OrderStatus.PENDING, outcome.status());
        assertEquals(NextAction.RATE_LIMITED, outcome.nextAction());
        server.verify();
    }

    @Test
    void pendingInLedgerDoesNotTriggerDuplicatePostDuringReconcile() {
        server.expect(once(), requestTo("/payments/" + order.orderId())).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("""
                        {"paymentId":"%s","status":"PENDING","amount":89000}
                        """.formatted(order.orderId()), MediaType.APPLICATION_JSON));

        var outcome = payments.reconcile(order);
        assertEquals(OrderStatus.PENDING, outcome.status());
        assertEquals(NextAction.STILL_PENDING, outcome.nextAction());
        server.verify();
    }

    @Test
    void staleSocketResetChecksLedgerAndImmediatelyRetriesOnceWhenMissing() {
        server.expect(once(), requestTo("/payments")).andExpect(method(HttpMethod.POST))
                .andRespond(request -> {
                    throw new java.net.SocketException("Connection reset");
                });
        server.expect(once(), requestTo("/payments/" + order.orderId())).andExpect(method(HttpMethod.GET))
                .andRespond(withStatus(HttpStatus.NOT_FOUND));
        server.expect(once(), requestTo("/payments")).andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess(approvedJson(89000), MediaType.APPLICATION_JSON));

        var outcome = payments.submit(order);
        assertEquals(OrderStatus.APPROVED, outcome.status());
        assertEquals(NextAction.COMPLETED, outcome.nextAction());
        server.verify();
    }

    @Test
    void readTimeoutChecksLedgerWithoutImmediateDuplicatePost() {
        server.expect(once(), requestTo("/payments")).andExpect(method(HttpMethod.POST))
                .andRespond(request -> {
                    throw new java.net.SocketTimeoutException("Read timed out");
                });
        server.expect(once(), requestTo("/payments/" + order.orderId())).andExpect(method(HttpMethod.GET))
                .andRespond(withStatus(HttpStatus.NOT_FOUND));

        var outcome = payments.submit(order);
        assertEquals(OrderStatus.PENDING, outcome.status());
        assertEquals(NextAction.MISSING_IN_LEDGER, outcome.nextAction());
        server.verify();
    }

    private String approvedJson(long amount) {
        return """
                {"paymentId":"%s","status":"APPROVED","amount":%d,"approvedAt":"2026-12-01T00:00:00Z"}
                """.formatted(order.orderId(), amount);
    }
}
