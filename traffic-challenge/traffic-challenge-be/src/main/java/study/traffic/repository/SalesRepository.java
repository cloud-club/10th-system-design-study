package study.traffic.repository;

import java.util.UUID;

import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import study.traffic.domain.entity.OrderEntity;

public interface SalesRepository extends Repository<OrderEntity, UUID> {
    @Query(value = "SELECT COALESCE(SUM(amount), 0) FROM orders WHERE status = 'APPROVED'", nativeQuery = true)
    long totalApprovedAmount();

    @Query("""
            select new study.traffic.domain.ProductSales(count(o), coalesce(sum(o.amount), 0))
            from OrderEntity o where o.productId = :productId and o.status = APPROVED
            """)
    study.traffic.domain.ProductSales productSales(long productId);
}
