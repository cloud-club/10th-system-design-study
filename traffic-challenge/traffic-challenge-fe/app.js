'use strict';

const view = document.querySelector('#view');
const numbers = new Intl.NumberFormat('ko-KR');
const money = amount => numbers.format(amount) + '원';
const records = new Map();
const processing = new Set();
let generation = 0;
let productId = null;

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
  return api('/presence/heartbeat', {
    userId: read('localStorage', 'moeum.user') || userId, tabId, productId
  }).catch(() => {});
}

let statsVersion = 0;
const displayedStats = new Map();
function refreshStats() {
  const version = ++statsVersion;
  const currentPage = generation;
  const metrics = [['#online', '/presence', 'count'], ['#sales', '/statistics/sales', 'totalAmount']];
  if (productId !== null) metrics.push(['#watchers', '/products/' + productId + '/presence', 'count']);
  for (const [selector, path, field] of metrics) {
    api(path).then(data => show(numbers.format(data[field]))).catch(() => show('—'));
    function show(value) {
      const node = document.querySelector(selector);
      if (node && currentPage === generation && version >= (displayedStats.get(selector) || 0)) {
        displayedStats.set(selector, version);
        node.textContent = value;
      }
    }
  }
}

function artwork(id) {
  const art = element('div', 'art tone' + ((Number(id) - 1) % 6));
  art.setAttribute('aria-hidden', 'true');
  art.append(element('span', 'shape'));
  return art;
}

function catalog(products) {
  document.title = '상품 목록 · 모음상점';
  const heading = element('div', 'heading');
  heading.append(element('h1', '', '상품 목록'), element('span', '', '총 ' + products.length + '개'));
  const grid = element('div', 'grid');
  for (const product of products) {
    const link = element('a', 'card');
    link.href = '#/products/' + encodeURIComponent(product.id);
    const info = element('div', 'card-info');
    const text = element('div');
    text.append(element('h2', '', product.name), element('span', 'price', money(product.price)));
    const arrow = element('span', 'arrow', '↗');
    arrow.setAttribute('aria-hidden', 'true');
    info.append(text, arrow);
    link.append(artwork(product.id), info);
    grid.append(link);
  }
  view.replaceChildren(heading, products.length ? grid : element('p', 'muted', '등록된 상품이 없습니다.'));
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
  const record = {orderId: uuid(), productId: product.id, amount: product.price, status: 'PENDING'};
  if (!persist(record)) {
    records.delete(product.id);
    document.querySelector('#order').replaceChildren(element('p', '', '주문을 시작하려면 브라우저의 세션 저장소를 허용해 주세요.'));
    return;
  }
  drawOrder(product);
  reconcile(record, true);
}

function drawOrder(product) {
  const area = document.querySelector('#order');
  if (!area || product.id !== productId) return;
  const record = recordFor(product.id);
  if (!record) {
    area.replaceChildren(button('주문하기', 'primary', () => buy(product)));
    return;
  }
  const approved = record.status === 'APPROVED';
  const pending = record.status === 'PENDING';
  const title = approved ? '결제 완료' : pending ? '결제 확인 중' : '결제 실패';
  const detail = approved ? money(record.amount) + ' 결제가 승인되었습니다.'
    : pending ? '결제 결과를 확인하면 이곳에 표시됩니다.' : '이 주문의 결제가 승인되지 않았습니다.';
  area.replaceChildren(element('h2', '', title), element('p', '', detail),
    element('p', 'receipt', '주문번호 ' + record.orderId));
  if (!pending) area.append(button('새로 주문하기', 'secondary', () => buy(product)));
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
function detail(product) {
  activeProduct = product;
  document.title = product.name + ' · 모음상점';
  const back = element('a', 'back', '← 상품 목록');
  back.href = '#/';
  const section = element('section', 'detail');
  const info = element('div');
  const watch = element('p', 'watch');
  const count = element('span', '', '—');
  count.id = 'watchers';
  watch.append(element('i'), '지금 ', count, '명이 보고 있어요');
  const order = element('div', 'order');
  order.id = 'order';
  order.setAttribute('aria-live', 'polite');
  info.append(watch, element('h1', '', product.name), element('p', 'description', product.description),
    element('p', 'detail-price', money(product.price)), order);
  section.append(artwork(product.id), info);
  view.replaceChildren(back, section);
  drawOrder(product);
  const record = recordFor(product.id);
  if (record) reconcile(record);
}

async function route() {
  const version = ++generation;
  const match = location.hash.match(/^#\/products\/(\d+)$/);
  productId = match ? Number(match[1]) : null;
  activeProduct = null;
  view.replaceChildren(element('p', 'loading', '상품을 불러오는 중입니다.'));
  window.scrollTo(0, 0);
  heartbeat().then(() => { if (version === generation) refreshStats(); });
  try {
    const data = await api(productId === null ? '/products' : '/products/' + productId);
    if (generation !== version) return;
    if (productId === null) catalog(data);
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
