package study.traffic.repository;

import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import study.traffic.domain.entity.ProductEntity;

import java.util.List;
import java.util.Optional;

public interface ProductRepository extends Repository<ProductEntity, Long> {
    interface Listing {
        long getId();
        String getName();
        String getDescription();
        long getPrice();
        long getOriginalPrice();
        long getApprovedOrderCount();
        long getApprovedSalesAmount();
    }

    String LISTING_SQL = """
            SELECT p.id, p.name, p.description, p.price,
                   GREATEST(p.price, COALESCE(lp.original_price, p.price)) AS originalPrice,
                   COALESCE(s.approved_order_count, 0) AS approvedOrderCount,
                   COALESCE(s.approved_sales_amount, 0) AS approvedSalesAmount
            FROM products p
            LEFT JOIN product_list_prices lp ON lp.product_id = p.id
            LEFT JOIN product_sales_totals s ON s.product_id = p.id
            """;

    @Query(value = LISTING_SQL + " ORDER BY p.id", nativeQuery = true)
    List<Listing> findListings();

    @Query(value = LISTING_SQL + " WHERE p.id = :id", nativeQuery = true)
    Optional<Listing> findListingById(long id);
}
