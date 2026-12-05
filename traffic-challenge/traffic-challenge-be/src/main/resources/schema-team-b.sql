-- Transactional outbox and retry state. Redis is a delivery accelerator, not the order ledger.
CREATE TABLE IF NOT EXISTS payment_jobs (
    order_id CHAR(36) PRIMARY KEY,
    available_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    publish_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    lease_until DATETIME(6),
    owner CHAR(36),
    attempts INT NOT NULL DEFAULT 0,
    INDEX idx_payment_jobs_due (available_at, publish_at),
    FOREIGN KEY (order_id) REFERENCES orders(order_id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS payment_admission (id INT PRIMARY KEY);
INSERT IGNORE INTO payment_admission (id) VALUES (1);
