package study.traffic;

import java.util.List;
import java.util.UUID;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api")
class StoreController {
    record Product(long id, String name, String description, long price) {}
    record Heartbeat(UUID userId, UUID tabId, Long productId) {}
    record Count(long count) {}
    record Sales(long totalAmount) {}

    // Use the database clock for writes and reads across all application replicas.
    private static final String ACTIVE_USERS = """
        SELECT COUNT(DISTINCT user_id) FROM presence_sessions
        WHERE last_seen > UTC_TIMESTAMP(6) - INTERVAL 30 SECOND
        """;

    private final JdbcClient db;

    StoreController(JdbcClient db) {
        this.db = db;
    }

    @GetMapping("/products")
    List<Product> products() {
        return db.sql("SELECT id, name, description, price FROM products ORDER BY id")
            .query(Product.class).list();
    }

    @GetMapping("/products/{id}")
    Product product(@PathVariable long id) {
        return db.sql("SELECT id, name, description, price FROM products WHERE id = ?")
            .param(id).query(Product.class).optional()
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Unknown product"));
    }

    @PostMapping("/presence/heartbeat")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void heartbeat(@RequestBody Heartbeat request) {
        if (request.userId() == null || request.tabId() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "userId and tabId are required");
        }
        try {
            db.sql("""
                INSERT INTO presence_sessions (user_id, tab_id, product_id, last_seen)
                VALUES (:user, :tab, :product, UTC_TIMESTAMP(6))
                ON DUPLICATE KEY UPDATE product_id = :product, last_seen = UTC_TIMESTAMP(6)
                """)
                .param("user", request.userId().toString()).param("tab", request.tabId().toString())
                .param("product", request.productId(), java.sql.Types.BIGINT).update();
        } catch (DataIntegrityViolationException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid product", e);
        }
    }

    @GetMapping("/presence")
    Count presence() {
        return new Count(db.sql(ACTIVE_USERS).query(Long.class).single());
    }

    @GetMapping("/products/{id}/presence")
    Count productPresence(@PathVariable long id) {
        product(id);
        return new Count(db.sql(ACTIVE_USERS + " AND product_id = ?").param(id).query(Long.class).single());
    }

    @GetMapping("/statistics/sales")
    Sales sales() {
        return new Sales(db.sql("SELECT COALESCE(SUM(amount), 0) FROM orders WHERE status = 'APPROVED'")
            .query(Long.class).single());
    }
}
