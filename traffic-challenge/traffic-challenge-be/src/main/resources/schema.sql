CREATE TABLE IF NOT EXISTS products (
    id BIGINT PRIMARY KEY,
    name VARCHAR(100) NOT NULL,
    description VARCHAR(255) NOT NULL,
    price BIGINT NOT NULL
) CHARACTER SET utf8mb4;

CREATE TABLE IF NOT EXISTS product_list_prices (
    product_id BIGINT PRIMARY KEY,
    original_price BIGINT NOT NULL,
    CHECK (original_price > 0),
    FOREIGN KEY (product_id) REFERENCES products(id) ON DELETE CASCADE
);

CREATE TABLE IF NOT EXISTS presence_sessions (
    user_id CHAR(36) NOT NULL,
    tab_id CHAR(36) NOT NULL,
    product_id BIGINT,
    last_seen DATETIME(6) NOT NULL,
    PRIMARY KEY (user_id, tab_id),
    INDEX idx_presence_last_seen_user (last_seen, user_id),
    INDEX idx_presence_product_last_seen_user (product_id, last_seen, user_id),
    FOREIGN KEY (product_id) REFERENCES products(id)
);

CREATE TABLE IF NOT EXISTS orders (
    order_id CHAR(36) PRIMARY KEY,
    product_id BIGINT NOT NULL,
    amount BIGINT NOT NULL,
    status VARCHAR(12) NOT NULL,
    next_check DATETIME(6) NOT NULL,
    INDEX idx_orders_pending (status, next_check),
    INDEX idx_orders_status_product_amount (status, product_id, amount),
    FOREIGN KEY (product_id) REFERENCES products(id)
);

CREATE TABLE IF NOT EXISTS order_receipts (
    order_id CHAR(36) PRIMARY KEY,
    received_at DATETIME(6) NOT NULL,
    FOREIGN KEY (order_id) REFERENCES orders(order_id) ON DELETE CASCADE
);
