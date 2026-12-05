-- Pause all order writers and run this after approved history and official seed orders are loaded.
START TRANSACTION;
DELETE FROM product_sales_totals;
INSERT INTO product_sales_totals (product_id, approved_order_count, approved_sales_amount)
SELECT product_id, COUNT(*), SUM(amount)
FROM orders
WHERE status = 'APPROVED'
GROUP BY product_id;
COMMIT;
