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

    @Test
    void stateReflectionIsRecordedOnlyAfterTransactionCommit() {
        var repository = mock(OrderRepository.class);
        var registry = new SimpleMeterRegistry();
        var service = new OrderService(repository, mock(PendingOrderWriter.class), mock(PaymentClient.class), registry);
        UUID id = UUID.randomUUID();
        when(repository.updatePending(id, OrderStatus.APPROVED)).thenReturn(1);
        org.springframework.transaction.support.TransactionSynchronizationManager.initSynchronization();
        try {
            service.applyOutcome(id, new PaymentClient.Outcome(OrderStatus.APPROVED, java.time.Instant.now().minusSeconds(2)));
            var timer = registry.get("traffic.order.state.reflection").timer();
            assertEquals(0, timer.count());
            org.springframework.transaction.support.TransactionSynchronizationManager.getSynchronizations()
                    .forEach(org.springframework.transaction.support.TransactionSynchronization::afterCommit);
            assertEquals(1, timer.count());
            assertTrue(timer.totalTime(java.util.concurrent.TimeUnit.SECONDS) >= 2);
        } finally {
            org.springframework.transaction.support.TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void rolledBackApprovalDoesNotRecordReflectionSuccess() {
        var repository = mock(OrderRepository.class);
        var registry = new SimpleMeterRegistry();
        var service = new OrderService(repository, mock(PendingOrderWriter.class), mock(PaymentClient.class), registry);
        UUID id = UUID.randomUUID();
        when(repository.updatePending(id, OrderStatus.APPROVED)).thenReturn(1);
        org.springframework.transaction.support.TransactionSynchronizationManager.initSynchronization();
        try {
            service.applyOutcome(id, new PaymentClient.Outcome(OrderStatus.APPROVED, java.time.Instant.now().minusSeconds(2)));
            org.springframework.transaction.support.TransactionSynchronizationManager.getSynchronizations().forEach(
                callback -> callback.afterCompletion(org.springframework.transaction.support.TransactionSynchronization.STATUS_ROLLED_BACK));
            assertEquals(0, registry.get("traffic.order.state.reflection").timer().count());
        } finally {
            org.springframework.transaction.support.TransactionSynchronizationManager.clearSynchronization();
        }
    }
}
