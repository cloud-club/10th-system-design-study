package study.traffic.service;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.transaction.TransactionSystemException;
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
    final UUID token = UUID.randomUUID();
    final PaymentLeaseStore.Claim firstClaim = new PaymentLeaseStore.Claim(order, token, true);
    final PaymentLeaseStore.Claim recoveredClaim = new PaymentLeaseStore.Claim(order, token, false);

    @Test void orderReturnsPendingAfterQueuingPublication() {
        var writer = mock(PendingOrderWriter.class);
        when(writer.create(id, 1)).thenReturn(order);
        assertEquals(order, new OrderService(orders, writer, stream).place(id, 1));
        var sequence = inOrder(writer, stream);
        sequence.verify(writer).create(id, 1);
        sequence.verify(stream).publishAfterCommit(id);
    }

    @Test void firstDeliverySubmitsAndAcknowledgesAfterFinish() {
        when(leases.claim(id)).thenReturn(firstClaim);
        when(client.submit(order)).thenReturn(new PaymentClient.Outcome(APPROVED, null));
        when(leases.finish(firstClaim, APPROVED)).thenReturn(1);
        consumer.handle(delivery);
        var sequence = inOrder(client, leases, stream);
        sequence.verify(client).submit(order);
        sequence.verify(leases).finish(firstClaim, APPROVED);
        sequence.verify(stream).acknowledge(delivery);
        verify(client, never()).reconcile(order);
    }

    @Test void recoveredWorkerLosingLeaseCannotAck() {
        when(leases.claim(id)).thenReturn(recoveredClaim);
        when(client.reconcile(order)).thenReturn(new PaymentClient.Outcome(APPROVED, null));
        when(leases.finish(recoveredClaim, APPROVED)).thenReturn(0);
        consumer.handle(delivery);
        verify(client, never()).submit(order);
        verifyNoInteractions(stream);
    }

    @Test void databaseFailureDoesNotAck() {
        when(leases.claim(id)).thenReturn(recoveredClaim);
        when(client.reconcile(order)).thenReturn(new PaymentClient.Outcome(FAILED, null));
        when(leases.finish(recoveredClaim, FAILED)).thenThrow(new TransactionSystemException("rollback"));
        assertEquals(PaymentProcessor.Result.RETRY, processor.process(id));
        consumer.handle(delivery);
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
