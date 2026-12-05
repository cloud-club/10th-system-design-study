package study.traffic.service;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutorService;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import study.traffic.client.PaymentClient;
import study.traffic.client.PaymentClient.NextAction;
import study.traffic.client.PaymentClient.Outcome;
import study.traffic.config.PaymentPacer;
import study.traffic.config.TrafficProperties.PaymentSettings;
import study.traffic.domain.Order;
import study.traffic.domain.entity.OrderEntity;
import study.traffic.domain.enums.OrderStatus;
import study.traffic.exception.BusinessException;
import study.traffic.exception.enums.BusinessErrorCode;
import study.traffic.repository.OrderRepository;
import study.traffic.repository.PendingOrderWriter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class OrderServiceTest {

    private final OrderRepository orders = mock(OrderRepository.class);
    private final PendingOrderWriter pendingOrders = mock(PendingOrderWriter.class);
    private final PaymentClient payments = mock(PaymentClient.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();

    private PaymentSettings defaultSettings(double ratePerSec, double burst, int maxConcurrent) {
        return new PaymentSettings(
                "http://localhost:8000",
                Duration.ofSeconds(2),
                Duration.ofSeconds(35),
                100,
                100,
                ratePerSec,
                burst,
                maxConcurrent,
                6,
                10,
                2,
                1,
                1000L,
                100);
    }

    @Test
    void placeReturnsPendingImmediatelyAndCompletesOrderWhenApproved() {
        PaymentSettings settings = defaultSettings(65.0, 20.0, 400);
        PaymentPacer pacer = new PaymentPacer(settings, registry);
        ExecutorService directExecutor = mock(ExecutorService.class);
        org.mockito.Mockito.doAnswer(inv -> {
            inv.<Runnable>getArgument(0).run();
            return null;
        }).when(directExecutor).execute(any());

        OrderService service = new OrderService(orders, pendingOrders, payments, pacer, settings, directExecutor, registry);

        UUID id = UUID.randomUUID();
        Order created = new Order(id, OrderStatus.PENDING, 89000, 1L);
        when(pendingOrders.create(id, 1L, 6)).thenReturn(created);
        when(payments.submit(created)).thenReturn(
                new Outcome(OrderStatus.APPROVED, Instant.parse("2026-12-05T08:00:05Z"), NextAction.COMPLETED));
        when(orders.completeOrder(id.toString(), "APPROVED")).thenReturn(1);
        when(orders.receivedAt(id.toString())).thenReturn(Optional.of(LocalDateTime.of(2026, 12, 5, 8, 0, 0)));

        Order returned = service.place(id, 1L);

        assertEquals(OrderStatus.PENDING, returned.status());
        verify(orders, times(1)).completeOrder(id.toString(), "APPROVED");
        assertEquals(1L, registry.get("traffic.order.approval").timer().count());
    }

    @Test
    void duplicateOrderWithDifferentProductThrowsConflict() {
        PaymentSettings settings = defaultSettings(65.0, 20.0, 400);
        PaymentPacer pacer = new PaymentPacer(settings, registry);
        ExecutorService executor = mock(ExecutorService.class);
        OrderService service = new OrderService(orders, pendingOrders, payments, pacer, settings, executor, registry);

        UUID id = UUID.randomUUID();
        when(pendingOrders.create(eq(id), eq(2L), anyInt())).thenThrow(new DuplicateKeyException("dup"));
        OrderEntity existing = OrderEntity.pending(id, 1L, 89000L, LocalDateTime.now());
        when(orders.findById(id)).thenReturn(Optional.of(existing));

        BusinessException ex = assertThrows(BusinessException.class, () -> service.place(id, 2L));
        assertEquals(BusinessErrorCode.ORDER_ID_CONFLICT, ex.getCode());
        verify(executor, never()).execute(any());
    }

    @Test
    void throttledOrderIsDeferredToPendingQueueWithoutCallingExternalPayment() {
        // Burst=1, so second immediate call cannot acquire token
        PaymentSettings settings = defaultSettings(1.0, 1.0, 400);
        PaymentPacer pacer = new PaymentPacer(settings, registry);
        try (PaymentPacer.Permit held = pacer.tryAcquire()) {
            ExecutorService executor = mock(ExecutorService.class);
            OrderService service = new OrderService(orders, pendingOrders, payments, pacer, settings, executor, registry);

            UUID id = UUID.randomUUID();
            Order order = new Order(id, OrderStatus.PENDING, 89000L, 1L);
            service.submitWithPacing(order);

            verify(payments, never()).submit(any());
            verify(orders, times(1)).reschedulePending(id.toString(), 1);
            assertEquals(1.0, registry.get("traffic.payment.deferred").counter().count());
        }
    }

    @Test
    void reconcileDoesNotRePostWhenLedgerReportsStillPending() {
        PaymentSettings settings = defaultSettings(65.0, 20.0, 400);
        PaymentPacer pacer = new PaymentPacer(settings, registry);
        ExecutorService executor = mock(ExecutorService.class);
        OrderService service = new OrderService(orders, pendingOrders, payments, pacer, settings, executor, registry);

        UUID id = UUID.randomUUID();
        Order order = new Order(id, OrderStatus.PENDING, 89000L, 1L);
        when(payments.lookup(order)).thenReturn(new Outcome(OrderStatus.PENDING, null, NextAction.STILL_PENDING));

        service.reconcileClaimedOrder(order);

        verify(payments, never()).submit(any());
        verify(orders, times(1)).reschedulePending(id.toString(), 2);
    }
}
