'use strict';

const view = document.querySelector('#view');
const numbers = new Intl.NumberFormat('ko-KR');
const money = amount => numbers.format(amount) + '원';
const records = new Map();
const processing = new Set();
let generation = 0;
let productId = null;
let checkout = false;
let catalogPage = 1;
const pageSize = 9;
const featuredIds = [1, 11, 7, 13, 9, 15];
const spectator = new URLSearchParams(location.search).get('spectator') === '1';

function uuid() {
  const bytes = crypto.getRandomValues(new Uint8Array(16));
  bytes[6] = (bytes[6] & 15) | 64;
  bytes[8] = (bytes[8] & 63) | 128;
  const hex = Array.from(bytes, n => n.toString(16).padStart(2, '0')).join('');
  return [hex.slice(0, 8), hex.slice(8, 12), hex.slice(12, 16), hex.slice(16, 20), hex.slice(20)].join('-');
}

function read(storage, key) {
  try { return window[storage].getItem(key); } catch { return null; }
}

function save(storage, key, value) {
  try { window[storage].setItem(key, value); return true; } catch { return false; }
}

// A duplicated tab inherits session storage. Reuse the tab identity only on a reload.
const reloading = performance.getEntriesByType('navigation')[0]?.type === 'reload';
const tabId = (reloading && read('sessionStorage', 'moeum.tab')) || uuid();
save('sessionStorage', 'moeum.tab', tabId);
const userId = read('localStorage', 'moeum.user') || uuid();
if (!read('localStorage', 'moeum.user')) save('localStorage', 'moeum.user', userId);

function element(tag, className, value) {
  const node = document.createElement(tag);
  if (className) node.className = className;
  if (value !== undefined) node.textContent = value;
  return node;
}

function button(label, style, action) {
  const node = element('button', style, label);
  node.type = 'button';
  node.onclick = action;
  return node;
}

async function api(path, body) {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), 15000);
  try {
    const response = await fetch('/api' + path, {
      signal: controller.signal,
      cache: 'no-store',
      ...(body && {method: 'POST', headers: {'Content-Type': 'application/json'}, body: JSON.stringify(body)})
    });
    if (!response.ok) {
      const error = new Error('API request failed');
      error.status = response.status;
      throw error;
    }
    if (response.status === 204) return null;
    const data = await response.text();
    return data ? JSON.parse(data) : null;
  } finally { clearTimeout(timer); }
}

function heartbeat() {
  if (spectator) return Promise.resolve();
  return api('/presence/heartbeat', {
    userId: read('localStorage', 'moeum.user') || userId, tabId, productId: checkout ? null : productId
  }).catch(() => {});
}

let statsVersion = 0;
const displayedStats = new Map();
function refreshStats() {
  const version = ++statsVersion;
  const currentPage = generation;
  const metrics = [['#online', '/presence', 'count'], ['#sales', '/statistics/sales', 'totalAmount']];
  if (productId !== null && !checkout) metrics.push(['#watchers', '/products/' + productId + '/presence', 'count']);
  for (const [selector, path, field] of metrics) {
    api(path).then(data => show(data[field])).catch(() => show(null));
    function show(value) {
      const node = document.querySelector(selector);
      if (node && currentPage === generation && version >= (displayedStats.get(selector) || 0)) {
        displayedStats.set(selector, version);
        const valid = Number.isFinite(value) && value >= 0;
        node.textContent = valid ? numbers.format(value) : '—';
        if (valid && selector === '#sales' && spectator && window.parent !== window) {
          window.parent.postMessage({type: 'traffic-challenge:sales', amount: value}, '*');
        }
      }
    }
  }
}

function artwork(id) {
  const art = element('div', 'art tone' + (Number(id) - 1));
  art.setAttribute('aria-hidden', 'true');
  art.append(element('span', 'shape'));
  return art;
}

function productPrices(product) {
  const row = element('div', 'product-prices');
  if (product.discountRate > 0) {
    row.append(element('strong', 'discount', product.discountRate + '% 할인'));
  }
  row.append(element('strong', 'sale-price', money(product.price)));
  if (product.originalPrice > product.price) {
    const listPrice = element('del', 'list-price', money(product.originalPrice));
    listPrice.setAttribute('aria-label', '정가 ' + money(product.originalPrice));
    row.append(listPrice);
  }
  return row;
}

function catalog(products) {
  document.title = '상품 목록 · CLOUD CLUB STORE';
  const heading = element('div', 'heading');
  heading.append(element('h1', '', '상품 목록'), element('span', '', '총 ' + products.length + '개'));
  const grid = element('div', 'grid');
  const pages = Math.max(1, Math.ceil(products.length / pageSize));
  catalogPage = Math.min(pages, catalogPage);
  const start = (catalogPage - 1) * pageSize;
  const byId = new Map(products.map(product => [product.id, product]));
  const featured = featuredIds.map(id => byId.get(id)).filter(Boolean);
  const ordered = featured.concat(products.filter(product => !featuredIds.includes(product.id)));
  for (const product of ordered.slice(start, start + pageSize)) {
    const link = element('a', 'card');
    link.href = '#/products/' + encodeURIComponent(product.id);
    const info = element('div', 'card-info');
    const text = element('div');
    text.append(element('h2', '', product.name), productPrices(product), productSales(product));
    const arrow = element('span', 'arrow', '↗');
    arrow.setAttribute('aria-hidden', 'true');
    info.append(text, arrow);
    link.append(artwork(product.id), info);
    grid.append(link);
  }
  const promo = element('section', 'promo');
  const time = element('time', 'promo-time', '17:00');
  time.dateTime = '2026-12-05T17:00:00+09:00';
  const promotion = element('div');
  promotion.append(element('small', '', 'GRAND OPEN'), element('p', '', 'BLACK FRIDAY'),
    element('span', '', '전 상품 특별 할인'));
  promo.append(promotion, time);
  view.replaceChildren(promo, heading, products.length ? grid : element('p', 'muted', '등록된 상품이 없습니다.'));
  if (pages > 1) {
    const pager = element('nav', 'pager');
    pager.setAttribute('aria-label', '상품 목록 페이지');
    for (const [label, offset] of [['이전', -1], ['다음', 1]]) {
      const change = button(label, 'page-button', () => {
        location.hash = '/?page=' + (catalogPage + offset);
      });
      change.disabled = catalogPage + offset < 1 || catalogPage + offset > pages;
      pager.append(change);
      if (offset < 0) pager.append(element('span', '', catalogPage + ' / ' + pages));
    }
    view.append(pager);
  }
}

function orderKey(id) { return 'moeum.order.' + id; }

function recordFor(id) {
  if (!records.has(id)) {
    try {
      const record = JSON.parse(read('sessionStorage', orderKey(id)));
      if (record?.productId === id && record.orderId) records.set(id, record);
    } catch { /* No recoverable order. */ }
  }
  return records.get(id);
}

function persist(record) {
  records.set(record.productId, record);
  return save('sessionStorage', orderKey(record.productId), JSON.stringify(record));
}

function buy(product) {
  const paymentHash = '#/products/' + product.id + '/payment';
  if (recordFor(product.id)?.status === 'PENDING') {
    location.hash = paymentHash;
    return;
  }
  const record = {orderId: uuid(), productId: product.id, product, amount: product.price, status: 'PENDING'};
  if (!persist(record)) {
    records.delete(product.id);
    document.querySelector('#order, .checkout-link').replaceWith(element('p', '', '주문을 시작하려면 브라우저의 세션 저장소를 허용해 주세요.'));
    return;
  }
  if (checkout) drawOrder(product);
  else location.hash = paymentHash;
  reconcile(record, true);
}

function drawOrder(product) {
  const area = document.querySelector('#order');
  if (!area || product.id !== productId) return;
  const record = recordFor(product.id);
  const state = record?.status ?? 'READY';
  const messages = {
    READY: ['주문 결제', '상품과 결제 금액을 확인해 주세요.', '결제 전'],
    PENDING: ['결제 진행 중입니다', '외부 결제 시스템에서 요청을 처리하고 있습니다.', '처리 중'],
    APPROVED: ['결제가 완료되었습니다', '주문하신 상품의 결제가 승인되었습니다.', '승인 완료'],
    FAILED: ['결제에 실패했습니다', '이 주문의 결제가 승인되지 않았습니다.', '실패']
  };
  const [title, description, status] = messages[state];
  area.dataset.state = state;
  const mark = element('span', 'payment-mark', {READY: '₩', APPROVED: '✓', FAILED: '!'}[state]);
  mark.setAttribute('aria-hidden', 'true');
  const summary = element('dl', 'payment-lines');
  summary.append(element('dt', '', product.name), element('dd', 'total', money(record?.amount ?? product.price)),
    element('dt', '', '결제 상태'), element('dd', 'payment-status', status));
  area.replaceChildren(mark, element('h1', '', title), element('p', 'payment-intro', description), summary);
  if (!record) {
    area.append(button(money(product.price) + ' 결제하기', 'primary', () => buy(product)));
  } else if (state === 'PENDING') {
    area.append(element('p', 'payment-note', '결제가 완료되면 결과를 안내합니다.'));
  } else {
    const back = element('a', 'secondary', '상품 목록으로');
    back.href = '#/?page=' + catalogPage;
    area.append(element('p', 'receipt', '주문번호 ' + record.orderId), back);
  }
}

// Recover the original intent before transmitting again, even if POST never returned.
async function reconcile(record, submitFirst = false) {
  if (processing.has(record.orderId) || record.status !== 'PENDING') return;
  processing.add(record.orderId);
  try {
    let result;
    if (!submitFirst) {
      try { result = await api('/orders/' + record.orderId); }
      catch (error) { if (error.status !== 404) throw error; }
    }
    if (!result) result = await api('/orders', {orderId: record.orderId, productId: record.productId});
    if (result.orderId === record.orderId && ['APPROVED','FAILED','PENDING'].includes(result.status)) {
      Object.assign(record, {status: result.status, amount: result.amount});
      persist(record);
      if (record.status !== 'PENDING' && productId === record.productId && activeProduct) {
        drawOrder(activeProduct);
        refreshStats();
      }
    }
  } catch { /* Unknown outcome. The same order ID is checked again below. */ }
  finally {
    processing.delete(record.orderId);
    if (record.status === 'PENDING' && productId === record.productId) {
      setTimeout(() => {
        if (productId === record.productId) reconcile(record);
      }, 2500);
    }
  }
}

let activeProduct = null;
function productSales(product) {
  return element('p', 'description',
    '누적 판매 ' + numbers.format(product.approvedOrderCount ?? 0) + '건 · ' +
    money(product.approvedSalesAmount ?? 0));
}

function detail(product) {
  activeProduct = product;
  document.title = product.name + ' · CLOUD CLUB STORE';
  const back = element('a', 'back', '← 상품 목록');
  back.href = '#/?page=' + catalogPage;
  const section = element('section', 'detail');
  const info = element('div');
  const watch = element('p', 'watch');
  const count = element('span', '', '—');
  count.id = 'watchers';
  watch.append(element('i'), '지금 ', count, '명이 보고 있어요');
  const action = button('구매하기', 'primary checkout-link', () => buy(product));
  const record = recordFor(product.id);
  if (record?.status === 'PENDING') action.textContent = '결제 상태 확인';
  info.append(watch, element('h1', '', product.name), element('p', 'description', product.description),
    productPrices(product), productSales(product), action);
  section.append(artwork(product.id), info);
  view.replaceChildren(back, section);
}

function payment(product) {
  activeProduct = product;
  document.title = '결제 · ' + product.name + ' · CLOUD CLUB STORE';
  const back = element('a', 'back', '← 상품 상세');
  back.href = '#/products/' + product.id;
  const section = element('section', 'payment');
  const record = recordFor(product.id);
  const order = element('div');
  order.id = 'order';
  order.setAttribute('aria-live', 'polite');
  section.append(order);
  view.replaceChildren(back, section);
  drawOrder(product);
  if (record) reconcile(record);
}

async function route() {
  const version = ++generation;
  const match = location.hash.match(/^#\/products\/(\d+)(\/payment)?$/);
  checkout = Boolean(match?.[2]);
  if (!match) {
    const page = Number(new URLSearchParams(location.hash.split('?')[1]).get('page'));
    catalogPage = Number.isSafeInteger(page) && page > 0 ? page : 1;
  }
  productId = match ? Number(match[1]) : null;
  activeProduct = null;
  document.querySelector('.event-board').hidden = productId !== null;
  view.replaceChildren(element('p', 'loading', '상품을 불러오는 중입니다.'));
  window.scrollTo(0, 0);
  heartbeat().then(() => { if (version === generation) refreshStats(); });
  try {
    const savedProduct = checkout && recordFor(productId)?.product;
    const data = savedProduct || await api(productId === null ? '/products' : '/products/' + productId);
    if (generation !== version) return;
    if (productId === null) catalog(data);
    else if (checkout) payment(data);
    else { detail(data); refreshStats(); }
  } catch (error) {
    if (generation !== version) return;
    const notice = element('section', 'notice');
    const back = element('a', 'back', '← 상품 목록');
    back.href = '#/';
    notice.append(element('h1', '', error.status === 404 ? '상품을 찾을 수 없습니다.' : '상품 정보를 불러오지 못했습니다.'),
      button('다시 불러오기', 'secondary', route));
    if (productId !== null) notice.prepend(back);
    view.replaceChildren(notice);
  }
}

window.addEventListener('hashchange', route);
window.addEventListener('pageshow', event => { if (event.persisted) route(); });
setInterval(heartbeat, 10000);
setInterval(refreshStats, 3000);
route();
