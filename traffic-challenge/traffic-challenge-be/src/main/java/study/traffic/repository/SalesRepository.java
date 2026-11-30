package study.traffic.repository;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class SalesRepository {
    private final JdbcClient db;

    public SalesRepository(JdbcClient db) {
        this.db = db;
    }

    public long totalApprovedAmount() {
        return db.sql("SELECT COALESCE(SUM(amount), 0) FROM orders WHERE status = 'APPROVED'")
            .query(Long.class).single();
    }
}
