const form = document.querySelector('#sources');
const query = new URLSearchParams(location.search);
const teams = [];

function shopUrl(value) {
  try {
    const url = new URL(value);
    if (!['https:', 'http:'].includes(url.protocol) || url.username || url.password) return null;
    return new URL('/', url.origin);
  } catch {
    return null;
  }
}

window.addEventListener('message', (event) => {
  const team = teams.find(({frame, origin}) =>
    event.source === frame.contentWindow && event.origin === origin);
  const data = event.data;
  if (!team || data?.type !== 'traffic-challenge:sales' ||
      !Number.isSafeInteger(data.amount) || data.amount < 0) return;
  team.amount.textContent = data.amount.toLocaleString('ko-KR') + '원';
  team.lastUpdated = Date.now();
  team.status.textContent = '최근 갱신 ' + new Date(team.lastUpdated).toLocaleTimeString('ko-KR');
});

for (const id of ['a', 'b', 'c']) {
  const name = id.toUpperCase() + '팀';
  const input = form.elements.namedItem(id);
  input.value = query.get(id) ?? (id === 'a' ? location.origin : '');
  const card = document.querySelector('#team').content.firstElementChild.cloneNode(true);
  card.querySelector('h2').textContent = name;
  const status = card.querySelector('small');
  document.querySelector('#teams').append(card);
  const url = shopUrl(input.value);
  if (!url) {
    status.textContent = input.value ? '상점 주소 확인 필요' : '상점 주소 미설정';
    continue;
  }
  url.searchParams.set('spectator', '1');
  const frame = document.createElement('iframe');
  frame.title = name + ' 상점 미리보기';
  frame.inert = true;
  frame.src = url.href;
  status.textContent = '첫 집계 수신 대기 중';
  teams.push({frame, origin:url.origin, status, amount:card.querySelector('strong'), lastUpdated:0, started:Date.now()});
  card.append(frame);
}

form.addEventListener('submit', (event) => {
  for (const input of form.querySelectorAll('input')) {
    if (input.value && !shopUrl(input.value)) {
      event.preventDefault();
      input.setCustomValidity('http 또는 https 상점 주소를 입력해 주세요.');
      input.reportValidity();
      break;
    }
  }
});
form.addEventListener('input', (event) => event.target.setCustomValidity(''));

setInterval(() => {
  for (const team of teams) {
    if (Date.now() - (team.lastUpdated || team.started) > 30000) {
      team.status.textContent = team.lastUpdated
        ? '갱신 지연 · 마지막 수신 ' + new Date(team.lastUpdated).toLocaleTimeString('ko-KR')
        : '상점 연결 확인 필요';
    }
  }
}, 5000);
