package study.traffic.repository;

import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import study.traffic.client.PaymentClient;
import study.traffic.domain.enums.OrderStatus;
import study.traffic.service.OrderService;

@Component
public class PaymentJobStore {
    private final JdbcTemplate jdbc;
    public PaymentJobStore(JdbcTemplate jdbc) { this.jdbc = jdbc; }

    public void recoverLegacy() {
        jdbc.update("""
            insert ignore into payment_jobs (order_id)
            select order_id from orders where status = 'PENDING'
            """);
    }

    public List<String> due(int limit) {
        return jdbc.queryForList("""
            select j.order_id from payment_jobs j join orders o on o.order_id = j.order_id
            where o.status = 'PENDING' and j.available_at <= UTC_TIMESTAMP(6)
            and (j.lease_until is null or j.lease_until <= UTC_TIMESTAMP(6))
            order by j.available_at, j.order_id limit ?
            """, String.class, limit);
    }

    public boolean publishable(String id) {
        return jdbc.update("""
            update payment_jobs set publish_at = UTC_TIMESTAMP(6) + interval 2 second
            where order_id = ? and publish_at <= UTC_TIMESTAMP(6)
            """, id) == 1;
    }

    public boolean claim(String id, String owner) {
        return jdbc.update("""
            update payment_jobs set owner = ?, lease_until = UTC_TIMESTAMP(6) + interval 8 second,
                attempts = attempts + 1
            where order_id = ? and available_at <= UTC_TIMESTAMP(6)
            and (lease_until is null or lease_until <= UTC_TIMESTAMP(6))
            """, owner, id) == 1;
    }

    public void renew(String id, String owner) {
        jdbc.update("""
            update payment_jobs set lease_until = UTC_TIMESTAMP(6) + interval 8 second
            where order_id = ? and owner = ? and lease_until > UTC_TIMESTAMP(6)
            """, id, owner);
    }

    @Transactional
    public void finish(String id, String owner, PaymentClient.Outcome outcome, OrderService orders) {
        var owners = jdbc.queryForList("""
            select owner from payment_jobs where order_id = ?
            and lease_until > UTC_TIMESTAMP(6) for update
            """, String.class, id);
        if (owners.isEmpty() || !owner.equals(owners.getFirst())) return;
        orders.applyOutcome(UUID.fromString(id), outcome);
        if (outcome.status() != OrderStatus.PENDING) {
            jdbc.update("delete from payment_jobs where order_id = ? and owner = ?", id, owner);
        } else {
            // Keep uncertain outcomes durable; bounded exponential backoff, at most four seconds.
            jdbc.update("""
                update payment_jobs set owner = null, lease_until = null,
                available_at = timestampadd(SECOND, least(4, pow(2, least(attempts, 2))), UTC_TIMESTAMP(6)),
                publish_at = UTC_TIMESTAMP(6)
                where order_id = ? and owner = ?
                """, id, owner);
        }
    }
}
