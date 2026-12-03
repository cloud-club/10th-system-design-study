package study.traffic.client;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import study.traffic.domain.Order;
import study.traffic.domain.enums.OrderStatus;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.*;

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
                .andRespond(withSuccess(result(89000), MediaType.APPLICATION_JSON));
        var outcome = payments.reconcile(order);
        assertEquals(OrderStatus.APPROVED, outcome.status());
        assertEquals(java.time.Instant.parse("2026-12-01T00:00:00Z"), outcome.approvedAt());
        server.verify();
    }

    @Test
    void mismatchedAmountLeavesOrderPending() {
        server.expect(requestTo("/payments/" + order.orderId()))
                .andRespond(withSuccess(result(1), MediaType.APPLICATION_JSON));
        assertEquals(OrderStatus.PENDING, payments.reconcile(order).status());
        server.verify();
    }

    private String result(long amount) {
        return """
                {"paymentId":"%s","status":"APPROVED","amount":%d,"approvedAt":"2026-12-01T00:00:00Z"}
                """.formatted(order.orderId(), amount);
    }
}
