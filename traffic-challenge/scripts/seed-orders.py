#!/usr/bin/env python3
"""Add an identical, retryable historical order dataset to the three team databases."""
import argparse
import json
import subprocess
import time

PREFIX = "00000000-0000-4000-8000-"
TOTAL = 30_000
BATCH = 10_000


def mysql(kubeconfig, team, sql):
    command = [
        "kubectl", "--kubeconfig", kubeconfig, "-n", team,
        "exec", "-i", "deploy/db", "--", "sh", "-c",
        'MYSQL_PWD="$MYSQL_PASSWORD" mysql --batch --skip-column-names '
        '-u "$MYSQL_USER" "$MYSQL_DATABASE"',
    ]
    return subprocess.check_output(command, input=sql, text=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--kubeconfig", required=True)
    args = parser.parse_args()
    teams = ["team-a", "team-b", "team-c"]
    products = [mysql(args.kubeconfig, team, "SELECT id,price FROM products ORDER BY id;") for team in teams]
    if not products[0] or len(set(products)) != 1:
        raise SystemExit("Team product IDs and prices must match before seeding.")
    inventory = [tuple(map(int, row.split())) for row in products[0].splitlines()]
    expected = sum(inventory[i % len(inventory)][1] for i in range(TOTAL))
    digits = " UNION ALL ".join(f"SELECT {n} AS n" for n in range(10))
    setup = f"""
CREATE TEMPORARY TABLE seed_offsets (n INT PRIMARY KEY);
INSERT INTO seed_offsets
SELECT a.n + b.n*10 + c.n*100 + d.n*1000
FROM ({digits}) a CROSS JOIN ({digits}) b
CROSS JOIN ({digits}) c CROSS JOIN ({digits}) d;
CREATE TEMPORARY TABLE seed_products (position INT PRIMARY KEY, product_id BIGINT, amount BIGINT);
INSERT INTO seed_products VALUES {','.join(f'({i},{pid},{price})' for i,(pid,price) in enumerate(inventory))};
"""
    for team in teams:
        started = time.monotonic()
        statements = [setup]
        for offset in range(0, TOTAL, BATCH):
            identifier = f"CONCAT('{PREFIX}',LPAD({offset}+n+1,12,'0'))"
            statements.append(f"""
START TRANSACTION;
INSERT INTO orders (order_id,product_id,amount,status,next_check)
SELECT {identifier},p.product_id,p.amount,'APPROVED','2026-11-01 00:00:00'
FROM seed_offsets JOIN seed_products p ON p.position=MOD({offset}+n,{len(inventory)})
ON DUPLICATE KEY UPDATE order_id=orders.order_id;
INSERT INTO order_receipts (order_id,received_at)
SELECT {identifier},'2026-11-01 00:00:00' FROM seed_offsets
ON DUPLICATE KEY UPDATE order_id=order_receipts.order_id;
COMMIT;
""")
        mysql(args.kubeconfig, team, "\n".join(statements))
        mysql(args.kubeconfig, team, "ANALYZE TABLE orders, order_receipts;")
        result = mysql(args.kubeconfig, team, f"""
SELECT COUNT(*),COALESCE(SUM(amount),0),
SUM(status='APPROVED'),
(SELECT COUNT(*) FROM order_receipts WHERE order_id LIKE '{PREFIX}%')
FROM orders WHERE order_id LIKE '{PREFIX}%';
""").strip()
        if result != f"{TOTAL}\t{expected}\t{TOTAL}\t{TOTAL}":
            raise SystemExit(f"{team}: unexpected seed result {result}; inspect before retrying")
        print(json.dumps({"team": team, "historical_orders": TOTAL,
                          "historical_amount": expected,
                          "seconds": round(time.monotonic()-started, 1)}), flush=True)


if __name__ == "__main__":
    main()
