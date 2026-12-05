-- Run once for each existing database. The column checks also allow safe reruns.
SET @ddl = IF(
    EXISTS (
        SELECT 1 FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'orders' AND COLUMN_NAME = 'processing_token'
    ),
    'DO 0',
    'ALTER TABLE orders ADD COLUMN processing_token CHAR(36) NULL'
);
PREPARE migration FROM @ddl;
EXECUTE migration;
DEALLOCATE PREPARE migration;

-- Existing orders may already have reached the payment ledger. Recover them with a GET first.
SET @ddl = IF(
    EXISTS (
        SELECT 1 FROM information_schema.COLUMNS
        WHERE TABLE_SCHEMA = DATABASE() AND TABLE_NAME = 'orders' AND COLUMN_NAME = 'payment_attempted'
    ),
    'DO 0',
    'ALTER TABLE orders ADD COLUMN payment_attempted BOOLEAN NOT NULL DEFAULT TRUE'
);
PREPARE migration FROM @ddl;
EXECUTE migration;
DEALLOCATE PREPARE migration;

CREATE TABLE IF NOT EXISTS product_sales_totals (
    product_id BIGINT PRIMARY KEY,
    approved_order_count BIGINT NOT NULL,
    approved_sales_amount BIGINT NOT NULL,
    FOREIGN KEY (product_id) REFERENCES products(id) ON DELETE CASCADE
) ENGINE=InnoDB;
