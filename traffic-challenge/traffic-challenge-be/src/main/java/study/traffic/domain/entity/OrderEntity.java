package study.traffic.domain.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import study.traffic.domain.Order;
import study.traffic.domain.enums.OrderStatus;

import java.time.LocalDateTime;
import java.util.UUID;

@Entity
@Table(name = "orders")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class OrderEntity {
    @Id
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(length = 36)
    private UUID orderId;
    private long productId;
    private long amount;
    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    private OrderStatus status;
    private LocalDateTime nextCheck;
    private boolean paymentAttempted;

    public static OrderEntity pending(UUID orderId, long productId, long amount, LocalDateTime nextCheck) {
        OrderEntity order = new OrderEntity();
        order.orderId = orderId;
        order.productId = productId;
        order.amount = amount;
        order.status = OrderStatus.PENDING;
        order.nextCheck = nextCheck;
        order.paymentAttempted = false;
        return order;
    }

    public Order toOrder() {
        return new Order(orderId, status, amount, productId);
    }
}
