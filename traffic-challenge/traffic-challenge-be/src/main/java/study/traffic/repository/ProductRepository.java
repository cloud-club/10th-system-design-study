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
    private final JdbcClient db;

    public List<Product> findAll() {
        return db.sql("SELECT id, name, description, price FROM products ORDER BY id")
                .query(Product.class)
                .list();
    }

    public Optional<Product> findById(long id) {
        return db.sql("SELECT id, name, description, price FROM products WHERE id = ?")
                .param(id)
                .query(Product.class)
                .optional();
    }
}
