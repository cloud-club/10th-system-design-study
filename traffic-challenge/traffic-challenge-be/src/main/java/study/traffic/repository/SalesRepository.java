package study.traffic.repository;

import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import study.traffic.domain.entity.OrderEntity;

import java.util.UUID;

public interface SalesRepository extends Repository<OrderEntity, UUID> {
    @Query(value = "SELECT COALESCE(SUM(approved_sales_amount), 0) FROM product_sales_totals", nativeQuery = true)
    long totalApprovedAmount();

}
