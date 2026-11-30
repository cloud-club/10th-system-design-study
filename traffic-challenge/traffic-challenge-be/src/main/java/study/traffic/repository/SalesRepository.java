package study.traffic.repository;

import lombok.RequiredArgsConstructor;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class SalesRepository {
    private final JdbcClient db;

    public long totalApprovedAmount() {
        return db.sql("SELECT COALESCE(SUM(amount), 0) FROM orders WHERE status = 'APPROVED'")
                .query(Long.class)
                .single();
    }
}
