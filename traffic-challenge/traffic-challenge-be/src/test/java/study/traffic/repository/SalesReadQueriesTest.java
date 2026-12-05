package study.traffic.repository;

import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.Query;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

import static org.junit.jupiter.api.Assertions.*;

class SalesReadQueriesTest {
    @Test void readsSalesWithoutScanningOrdersAndIncludesUnsoldProducts() throws Exception {
        try (var source = new SingleConnectionDataSource("jdbc:h2:mem:salesRead;MODE=MySQL", true)) {
            var db = new JdbcTemplate(source);
            db.execute("CREATE TABLE products(id BIGINT PRIMARY KEY, name VARCHAR, description VARCHAR, price BIGINT)");
            db.execute("CREATE TABLE product_list_prices(product_id BIGINT PRIMARY KEY, original_price BIGINT)");
            db.execute("CREATE TABLE product_sales_totals(product_id BIGINT PRIMARY KEY, approved_order_count BIGINT, approved_sales_amount BIGINT)");
            String total = SalesRepository.class.getMethod("totalApprovedAmount").getAnnotation(Query.class).value();
            String detail = ProductRepository.class.getMethod("findListingById", long.class)
                    .getAnnotation(Query.class).value().replace(":id", "?");
            assertEquals(0L, db.queryForObject(total, Long.class));
            db.update("INSERT INTO products VALUES (1,'A','A',100),(2,'B','B',200),(3,'C','C',300)");
            db.update("INSERT INTO product_sales_totals VALUES (1,3,300),(2,1,200)");
            assertEquals(500L, db.queryForObject(total, Long.class));
            var sold = db.queryForMap(detail, 1);
            assertEquals(3L, sold.get("approvedOrderCount"));
            assertEquals(300L, sold.get("approvedSalesAmount"));
            var unsold = db.queryForMap(detail, 3);
            assertEquals(0L, unsold.get("approvedOrderCount"));
            assertEquals(0L, unsold.get("approvedSalesAmount"));
            assertTrue(db.queryForList(detail, 4).isEmpty());
        }
    }
}
