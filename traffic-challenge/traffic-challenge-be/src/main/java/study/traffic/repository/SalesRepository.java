package study.traffic.repository;

import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import study.traffic.domain.entity.OrderEntity;

import java.util.UUID;

public interface SalesRepository extends Repository<OrderEntity, UUID> {
    @Query("select coalesce(sum(o.amount), 0) from OrderEntity o where o.status = APPROVED")
    long totalApprovedAmount();

    @Query("""
            select new study.traffic.domain.ProductSales(count(o), coalesce(sum(o.amount), 0))
            from OrderEntity o where o.productId = :productId and o.status = APPROVED
            """)
    study.traffic.domain.ProductSales productSales(long productId);
}
