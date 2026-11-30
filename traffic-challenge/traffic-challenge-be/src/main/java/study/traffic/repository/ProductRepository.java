package study.traffic.repository;

import lombok.RequiredArgsConstructor;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import study.traffic.domain.Product;

import java.util.List;
import java.util.Optional;

@Repository
@RequiredArgsConstructor
public class ProductRepository {
    private static final String PRODUCT_QUERY = """
            SELECT p.id, p.name, p.description, p.price,
                   GREATEST(p.price, COALESCE(l.original_price, p.price)) AS original_price
            FROM products p
            LEFT JOIN product_list_prices l ON l.product_id = p.id
            """;

    private final JdbcClient db;

    public List<Product> findAll() {
        return db.sql(PRODUCT_QUERY + " ORDER BY p.id")
                .query(Product.class)
                .list();
    }

    public Optional<Product> findById(long id) {
        return db.sql(PRODUCT_QUERY + " WHERE p.id = ?")
                .param(id)
                .query(Product.class)
                .optional();
    }
}
