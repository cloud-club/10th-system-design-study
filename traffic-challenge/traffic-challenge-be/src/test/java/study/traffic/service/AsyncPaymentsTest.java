package study.traffic.service;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import study.traffic.client.PaymentClient;
import study.traffic.domain.Order;
import study.traffic.domain.enums.OrderStatus;
import study.traffic.repository.PaymentJobStore;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class AsyncPaymentsTest {
    @Test
    void redisOutageStillProcessesDurableDatabaseJobs() throws Exception {
        var jobs = mock(PaymentJobStore.class);
        var orders = mock(OrderService.class);
        var payments = mock(PaymentClient.class);
        var redis = mock(StringRedisTemplate.class);
        var id = UUID.randomUUID();
        when(jobs.due(anyInt())).thenReturn(List.of(id.toString()));
        when(jobs.publishable(id.toString())).thenReturn(true);
        when(redis.opsForStream()).thenThrow(new RedisConnectionFailureException("offline"));
        when(jobs.claim(eq(id.toString()), anyString())).thenReturn(true);
        var order = new Order(id, OrderStatus.PENDING, 100, 1);
        var outcome = new PaymentClient.Outcome(OrderStatus.APPROVED, null);
        when(orders.order(id)).thenReturn(order);
        when(payments.reconcile(order)).thenReturn(outcome);
        var worker = new AsyncPayments(jobs, orders, payments, redis, new SimpleMeterRegistry(), 1);
        try {
            worker.dispatch();
            verify(jobs, timeout(2000)).finish(eq(id.toString()), anyString(), eq(outcome), eq(orders));
        } finally { worker.close(); }
    }

    @Test
    void failedClaimNeverCallsPayment() throws Exception {
        var jobs = mock(PaymentJobStore.class);
        var orders = mock(OrderService.class);
        var payments = mock(PaymentClient.class);
        var redis = mock(StringRedisTemplate.class);
        when(jobs.due(anyInt())).thenReturn(List.of(UUID.randomUUID().toString()));
        when(redis.opsForStream()).thenThrow(new RedisConnectionFailureException("offline"));
        var worker = new AsyncPayments(jobs, orders, payments, redis, new SimpleMeterRegistry(), 1);
        try {
            worker.dispatch();
            verifyNoInteractions(payments, orders);
        } finally { worker.close(); }
    }
}
