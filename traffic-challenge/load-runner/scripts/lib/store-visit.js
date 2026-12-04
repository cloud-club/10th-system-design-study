import http from 'k6/http';
import { check } from 'k6';
import exec from 'k6/execution';
import { Counter, Gauge } from 'k6/metrics';

const visits = new Counter('store_visits_started');
const target = new Gauge('store_visits_target_per_second');

const base = __ENV.BASE_URL + '/api';
const json = { headers: { 'Content-Type': 'application/json' } };

function ok(response) {
  return check(response, { 'API 요청 성공': r => r.status >= 200 && r.status < 300 });
}

export function visitStore() {
  visits.add(1);
  const elapsed = (Date.now() - exec.scenario.startTime) / 1000;
  const inSurge = __ENV.SURGE_VISITS_PER_SECOND && elapsed >= 300 && elapsed < 600;
  const targetRate = Number(inSurge ? __ENV.SURGE_VISITS_PER_SECOND : __ENV.TARGET_VISITS_PER_SECOND);
  target.add(targetRate);
  const visit = exec.scenario.iterationInTest;
  const list = http.get(base + '/products');
  if (!ok(list)) return;
  const products = list.json();
  if (!check(products, { '조회할 상품 있음': items => Array.isArray(items) && items.length > 0 })) return;

  // 열 번 중 일곱 번은 첫 상품, 나머지는 다른 상품을 차례대로 조회한다.
  const other = products.length > 1 ? 1 + (Math.floor(visit / 10) * 3 + visit % 10 - 7) % (products.length - 1) : 0;
  const product = products[visit % 10 < 7 ? 0 : other];
  ok(http.get(base + '/products/' + product.id, { tags: { name: '상품 상세' } }));
  ok(http.post(base + '/presence/heartbeat', JSON.stringify({
    userId: crypto.randomUUID(), tabId: crypto.randomUUID(), productId: product.id
  }), json));
  ok(http.get(base + '/presence'));
  ok(http.get(base + '/statistics/sales'));

  if (visit % 5 === 4) {
    const orderId = crypto.randomUUID();
    const productId = products[Math.floor(visit / 5) % products.length].id;
    if (ok(http.post(base + '/orders', JSON.stringify({ orderId, productId }), json))) {
      ok(http.get(base + '/orders/' + orderId, { tags: { name: '주문 상태' } }));
    }
  }
}

export function rehearsal(rate, seconds, preAllocatedVUs) {
  return {
    scenarios: { visits: {
      executor: 'constant-arrival-rate', rate, timeUnit: seconds + 's', duration: '10m',
      env: { TARGET_VISITS_PER_SECOND: String(rate / seconds) },
      preAllocatedVUs, maxVUs: preAllocatedVUs * 2, gracefulStop: '30s'
    } },
    thresholds: { checks: ['rate==1'], dropped_iterations: ['count==0'] }
  };
}
