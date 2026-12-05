package study.traffic.service;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import study.traffic.client.PaymentClient;
import study.traffic.domain.enums.OrderStatus;
import study.traffic.repository.PaymentJobStore;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.*;

class PaymentJobStoreTest {
    @Test
    void expiredLeaseCannotChangeOrderOutcome() {
        var jdbc = mock(JdbcTemplate.class);
        var orders = mock(OrderService.class);
        when(jdbc.queryForList(anyString(), eq(String.class), eq("order"))).thenReturn(List.of());
        new PaymentJobStore(jdbc).finish("order", "old-worker", new PaymentClient.Outcome(OrderStatus.APPROVED, null), orders);
        verifyNoInteractions(orders);
        verify(jdbc, never()).update(anyString(), any(Object[].class));
    }

    @Test
    void previousOwnerCannotFinishReclaimedWork() {
        var jdbc = mock(JdbcTemplate.class);
        var orders = mock(OrderService.class);
        when(jdbc.queryForList(anyString(), eq(String.class), eq("order"))).thenReturn(List.of("new-worker"));
        new PaymentJobStore(jdbc).finish("order", "old-worker", new PaymentClient.Outcome(OrderStatus.FAILED, null), orders);
        verifyNoInteractions(orders);
    }
}
