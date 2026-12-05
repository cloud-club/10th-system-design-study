package study.traffic.service;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.connection.stream.RecordId;
import study.traffic.client.PaymentClient;
import study.traffic.client.PaymentStream;
import study.traffic.domain.Order;
import study.traffic.domain.entity.OrderEntity;
import study.traffic.repository.OrderRepository;
import study.traffic.repository.PaymentLeaseStore;
import study.traffic.repository.PendingOrderWriter;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static study.traffic.domain.enums.OrderStatus.*;

class PaymentFlowTest {
    final UUID id = UUID.randomUUID();
    final Order order = new Order(id, PENDING, 900, 1);
    final PaymentStream stream = mock(PaymentStream.class);
    final PaymentLeaseStore leases = mock(PaymentLeaseStore.class);
    final PaymentClient client = mock(PaymentClient.class);
    final OrderRepository orders = mock(OrderRepository.class);
    final PaymentProcessor processor = new PaymentProcessor(orders, client, leases, new SimpleMeterRegistry());
    final PaymentConsumer consumer = new PaymentConsumer(stream, processor);
    final PaymentStream.Delivery delivery = new PaymentStream.Delivery(RecordId.of("1-0"), id);
    final LocalDateTime lease = LocalDateTime.now();

    @Test void orderReturnsPendingAfterQueuingPublication() {
        var writer = mock(PendingOrderWriter.class);
        when(writer.create(id, 1)).thenReturn(order);
        assertEquals(order, new OrderService(orders, writer, stream).place(id, 1));
        var sequence = inOrder(writer, stream);
        sequence.verify(writer).create(id, 1);
        sequence.verify(stream).publishAfterCommit(id);
    }

    @Test void firstDeliverySubmitsAndAcknowledgesAfterFinish() {
        when(leases.claim(id)).thenReturn(new PaymentLeaseStore.Claim(order, lease, true));
        when(client.submit(order)).thenReturn(new PaymentClient.Outcome(APPROVED, null));
        when(leases.finish(id, lease, APPROVED)).thenReturn(1);
        consumer.handle(delivery);
        var sequence = inOrder(client, leases, stream);
        sequence.verify(client).submit(order);
        sequence.verify(leases).finish(id, lease, APPROVED);
        sequence.verify(stream).acknowledge(delivery);
        verify(client, never()).reconcile(order);
    }

    @Test void recoveredWorkerLosingLeaseCannotAck() {
        when(leases.claim(id)).thenReturn(new PaymentLeaseStore.Claim(order, lease, false));
        when(client.reconcile(order)).thenReturn(new PaymentClient.Outcome(APPROVED, null));
        when(leases.finish(id, lease, APPROVED)).thenReturn(0);
        consumer.handle(delivery);
        verify(client, never()).submit(order);
        verifyNoInteractions(stream);
    }

    @Test void databaseFailureDoesNotAck() {
        when(leases.claim(id)).thenReturn(new PaymentLeaseStore.Claim(order, lease, false));
        when(client.reconcile(order)).thenReturn(new PaymentClient.Outcome(FAILED, null));
        when(leases.finish(id, lease, FAILED)).thenThrow(new IllegalStateException("rollback"));
        assertThrows(IllegalStateException.class, () -> consumer.handle(delivery));
        verifyNoInteractions(stream);
    }

    @Test void duplicateAfterCommitOnlyAcknowledges() {
        var entity = mock(OrderEntity.class);
        when(entity.toOrder()).thenReturn(new Order(id, APPROVED, 900, 1));
        when(orders.findById(id)).thenReturn(Optional.of(entity));
        consumer.handle(delivery);
        verify(stream).acknowledge(delivery);
        verifyNoInteractions(client);
    }
}
