const byId = id => document.getElementById(id);
const runner = window.operatorRunner || ('http://' + location.hostname + ':18805');
const catalog = window.publicScenarios;
let latest = null;
let busy = false;
let seq = 0;

let previewKey = null;

async function updatePreview() {
  const name = byId('script').value;
  const key = JSON.stringify([name, latest?.versions?.[name]]);
  if (previewKey === key) return;
  previewKey = key;
  const panel = byId('script-preview');
  panel.hidden = !name;
  byId('scenario-title').textContent = name;
  byId('scenario-description').textContent = '스크립트를 불러오는 중…';
  byId('scenario-source').textContent = '';
  panel.querySelector('details').hidden = true;
  if (!name) return;
  if (catalog) {
    const scenario = catalog.find(item => item.file === name);
    byId('scenario-title').textContent = scenario.title;
    byId('scenario-description').textContent = scenario.description;
    return;
  }
  try {
    const response = await fetch(runner + '/scripts/' + encodeURIComponent(name));
    if (!response.ok) throw Error();
    const {source} = await response.json();
    if (previewKey !== key) return;
    const title = source.match(/^\/\/ @title (.+)$/m);
    const description = source.match(/^\/\/ @description (.+)$/m);
    byId('scenario-title').textContent = title?.[1] || name;
    byId('scenario-description').textContent = description?.[1] || '등록된 설명이 없어요. 원문에서 요청 경로와 실행 조건을 확인하세요.';
    byId('scenario-source').textContent = source;
    panel.querySelector('details').hidden = false;
  } catch {
    if (previewKey !== key) return;
    byId('scenario-description').textContent = '스크립트를 불러오지 못했어요.';
    previewKey = null;
  }
}

function selectedTeams() {
  return [...byId('targets').querySelectorAll('input:checked')].map(input => input.value);
}

function updateButtons() {
  const teams = selectedTeams();
  const active = team => latest?.runs[team]?.active;
  byId('start').disabled = Boolean(catalog) || busy || !latest || !teams.length || !byId('script').value || teams.some(active);
  byId('stop').disabled = Boolean(catalog) || busy || !latest || !teams.some(active);
}

function render(state) {
  const first = !byId('targets').childElementCount;
  const selected = selectedTeams();
  const enabled = state.teams;
  const key = enabled.join(',');
  if (first || byId('targets').dataset.key !== key) {
    byId('targets').dataset.key = key;
    byId('targets').replaceChildren(...['A', 'B', 'C'].map(team => {
      const label = document.createElement('label');
      const input = document.createElement('input');
      input.type = 'checkbox';
      input.value = team;
      input.disabled = !enabled.includes(team);
      input.checked = !input.disabled && (first ? team === 'A' : selected.includes(team));
      label.append(input, team + '팀');
      return label;
    }));
  }
  const menu = byId('script');
  if (JSON.stringify([...menu.options].map(o => o.value)) !== JSON.stringify(state.scripts)) {
    const previous = menu.value;
    const labels = { 'normal-live.js': '평상시 트래픽 (10분)', 'surge-live.js': '공식 폭주 테스트 (15분)' };
    menu.replaceChildren(...state.scripts.map(name => new Option(labels[name] || name, name)));
    if (state.scripts.includes(previous)) menu.value = previous;
    else if (state.scripts.includes('normal-live.js')) menu.value = 'normal-live.js';
  }
  byId('run-state').replaceChildren(...['A', 'B', 'C'].map(team => {
    const row = document.createElement('div');
    row.className = 'team-row';
    const run = state.runs[team];
    const name = document.createElement('strong');
    name.textContent = team + '팀';
    const detail = document.createElement('small');
    detail.textContent = run?.script || '';
    const status = document.createElement('span');
    status.className = 'run-status';
    status.textContent = catalog ? '운영자 화면에서 확인' : run?.state || (enabled.includes(team) ? '대기' : '대상 미설정');
    status.dataset.state = status.textContent;
    row.append(name, detail, status);
    return row;
  }));
  latest = state;
  updatePreview();
  updateButtons();
}

async function refresh() {
  if (busy || byId('traffic').hidden) return;
  if (catalog) {
    render({teams: ['A', 'B', 'C'], scripts: catalog.map(item => item.file), runs: {}});
    byId('notice').textContent = '팀별 실행과 스크립트 원문 조회는 운영자 연결에서 사용할 수 있어요.';
    return;
  }
  const id = ++seq;
  try {
    const res = await fetch(runner + '/state');
    if (!res.ok) throw Error();
    const state = await res.json();
    if (id !== seq) return;
    render(state);
    if (byId('notice').dataset.offline) byId('notice').textContent = '';
    delete byId('notice').dataset.offline;
  } catch {
    if (id !== seq) return;
    latest = null;
    byId('notice').dataset.offline = 'true';
    byId('notice').textContent = '로컬 k6 실행 서비스 연결을 확인해 주세요.';
    updateButtons();
  }
}

async function command(action) {
  busy = true;
  ++seq;
  updateButtons();
  try {
    const res = await fetch(runner + '/' + action, {
      method: 'POST', headers: {'Content-Type': 'application/json'},
      body: JSON.stringify({teams: selectedTeams(), script: byId('script').value})
    });
    const body = await res.json();
    if (!res.ok) throw Error(body.message || '요청을 처리하지 못했습니다.');
    render(body);
    byId('notice').textContent = action === 'start' ? '실행 요청을 보냈어요.' : '중지를 요청했어요.';
  } catch (error) {
    byId('notice').textContent = error.message;
  } finally {
    busy = false;
    updateButtons();
    refresh();
  }
}

function showOpsTab() {
  const traffic = location.hash === '#traffic';
  byId('comparison').hidden = traffic;
  byId('traffic').hidden = !traffic;
  for (const link of document.querySelectorAll('.ops-tabs a')) {
    if (link.hash === (traffic ? '#traffic' : '#comparison')) link.setAttribute('aria-current', 'page');
    else link.removeAttribute('aria-current');
  }
  refresh();
}
byId('script').addEventListener('change', updatePreview);
byId('targets').addEventListener('change', updateButtons);
byId('start').onclick = () => command('start');
byId('stop').onclick = () => command('stop');
window.addEventListener('hashchange', showOpsTab);
showOpsTab();
if (!catalog) setInterval(refresh, 2500);
