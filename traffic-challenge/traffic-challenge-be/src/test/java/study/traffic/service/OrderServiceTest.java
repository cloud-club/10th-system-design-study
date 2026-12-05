package study.traffic.service;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import study.traffic.client.PaymentClient;
import study.traffic.domain.Order;
import study.traffic.domain.enums.OrderStatus;
import study.traffic.repository.OrderRepository;
import study.traffic.repository.PendingOrderWriter;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class OrderServiceTest {
    @Test
    void asyncReceiptReturnsPersistedPendingWithoutWaitingForExternalPayment() {
        var repository = mock(OrderRepository.class);
        var writer = mock(PendingOrderWriter.class);
        var payments = mock(PaymentClient.class);
        var service = new OrderService(repository, writer, payments, new SimpleMeterRegistry());
        ReflectionTestUtils.setField(service, "asynchronous", true);
        UUID id = UUID.randomUUID();
        var pending = new Order(id, OrderStatus.PENDING, 89000, 1);
        when(writer.create(id, 1)).thenReturn(pending);
        assertEquals(pending, service.place(id, 1));
        verifyNoInteractions(payments, repository);
    }
}
