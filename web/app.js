'use strict';
const { banks } = BankingEvents;
const pages = {
  overview: ['grid', 'Overview', 'Operations overview'],
  situations: ['layers', 'Situations', 'Situations'],
  events: ['stream', 'Event stream', 'Event stream'],
  policies: ['tune', 'Policies', 'Alert policies']
};
const source = new URLSearchParams(location.search).get('source');
const loopback = ['localhost', '127.0.0.1'].includes(location.hostname) && location.protocol === 'http:';
const services = loopback && source === 'services';
const apiMode = services || (loopback && source === 'api');
let accessToken = '';
const demo = apiMode ? null : BankingEventsDemo.createDemo();
const $ = selector => document.querySelector(selector);
const esc = value => String(value).replaceAll('&', '&amp;').replaceAll('<', '&lt;')
  .replaceAll('>', '&gt;').replaceAll('"', '&quot;').replaceAll("'", '&#39;');
const capital = v => v[0].toUpperCase() + v.slice(1);
const time = t => new Date(t).toISOString().slice(11, 19);
const number = n => n.toLocaleString('en-US');
const bankName = id => banks.find(b => b.id === id).name;
const bankTag = id => `<span class="bank-tag">${bankMark(id)}${bankName(id)}</span>`;
const severity = level => `<span class="badge ${level}">${icon(level, 14)}${capital(level)}</span>`;
const status = value => `<span class="status ${value}"><i></i>${capital(value)}</span>`;
const unit = (v, u) => number(v) + (u === '%' || u === '/min' ? '' : ' ') + u;
const kind = k => `<span class="kind ${k}"><i></i>${Charts.kinds[k]}</span>`;
const rule = id => data.policies.find(p => p.id === id);
const limit = 20;
let data = { events: [], situations: [], policies: BankingEvents.policies };
let chartX = null;
let page, now = Date.now(), minutes = 60, bank = '', paused = false;
let filter = {}, offset = 0, lastRequest = 0, offline = false, toastTimer;

function age(t) {
  const seconds = Math.max(0, Math.floor((now - Date.parse(t)) / 1000));
  if (seconds < 60) return seconds + 's';
  if (seconds < 3600) return Math.floor(seconds / 60) + 'm';
  return seconds < 86400 ? Math.floor(seconds / 3600) + 'h' : Math.floor(seconds / 86400) + 'd';
}

async function api(path, method = 'GET', body) {
  const headers = { 'Content-Type': 'application/json' };
  if (services) headers.Authorization = 'Bearer ' + accessToken;
  const response = await fetch('/api/v1/' + path, {
    method, headers, body: JSON.stringify(body), redirect: 'error', cache: 'no-store'
  });
  const result = await response.json().catch(() => null);
  if (!response.ok) {
    if (response.status === 401) throw new Error('Check your access token and try again.');
    if (response.status === 403) throw new Error('Permission denied. Policy changes require an admin token.');
    if (response.status === 409) throw new Error('This record changed. Close the panel and reopen it to see the latest version.');
    throw new Error(result?.error || 'Service unavailable');
  }
  return result;
}

async function loadSnapshot() {
  if (!services) return api('snapshot');
  const [snapshot, policies] = await Promise.all([api('snapshot'), api('policies')]);
  return { ...snapshot, policies };
}

async function refresh(automatic = false) {
  if (services && !accessToken) return;
  const request = ++lastRequest;
  if (apiMode) {
    try {
      const snapshot = await loadSnapshot();
      if (request !== lastRequest) return;
      data = snapshot;
      offline = false;
    } catch {
      offline = true;
    }
  } else {
    data = { situations: demo.engine.list(), events: demo.engine.recent(), policies: demo.engine.policies };
  }
  now = Date.now();
  updateLive();
  render(automatic);
}

function toast(message) {
  $('#toast').textContent = message;
  $('#toast').classList.add('show');
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => $('#toast').classList.remove('show'), 3300);
}

function updateLive() {
  const live = $('#live');
  const name = services ? 'Services' : apiMode ? 'Local API' : 'Demo';
  const text = offline ? 'API offline' : paused ? name + ' paused' : apiMode ? name : 'Live demo';
  const title = (paused ? 'Resume' : 'Pause') + (apiMode ? ' refresh' : ' simulation');
  live.className = 'live' + (paused || offline ? ' paused' : '');
  live.title = title;
  live.setAttribute('aria-label', title);
  live.innerHTML = `<i></i>${text}<span>${icon(paused ? 'play' : 'pause', 15)}</span>`;
}

function select(id, label, items, value = '', glyph = '') {
  return `<label class="select ${glyph ? 'with-icon' : ''}">${glyph ? icon(glyph, 17) : ''}
    <select id="${id}" aria-label="${label}">
      ${items.map(([key, name]) =>
        `<option value="${key}" ${String(value) === key ? 'selected' : ''}>${name}</option>`).join('')}
    </select>${icon('down', 14)}</label>`;
}

function shell() {
  const bankFilter = select('bank', 'Bank', [['', 'All banks'], ...banks.map(b => [b.id, b.name])], bank, 'bank');
  const range = select('range', 'Time range', [['15', 'Last 15 min'], ['30', 'Last 30 min'], ['60', 'Last hour']], minutes, 'time');
  const statusFilter = select('status', 'Situation status',
    [['', 'All statuses'], ['active', 'Active'], ['open', 'Open'], ['acknowledged', 'Acknowledged'], ['resolved', 'Resolved']], filter.status);
  const severityFilter = select('severity', 'Severity',
    [['', 'All severities'], ['critical', 'Critical'], ['high', 'High'], ['medium', 'Medium']], filter.severity);
  const outcomeFilter = select('outcome', 'Outcome',
    [['', 'All outcomes'], ['alerts', 'Alerts only'], ['opened', 'Opened'], ['grouped', 'Grouped'], ['filtered', 'Filtered']], filter.outcome);
  const kindFilter = select('kind', 'Event type', [['', 'All types'], ...Object.entries(Charts.kinds)], filter.kind);
  const search = `<label class="search">${icon('search', 17)}<input id="search" type="search" autocomplete="off"
    value="${esc(filter.search || '')}" aria-label="Search ${page}" placeholder="Search ${page}…"></label>`;
  const simulate = apiMode ? `<button class="primary" data-action="help">${icon('code')}Send events</button>`
    : `<button class="primary" data-action="simulate">${icon('zap', 17)}Simulate event</button>`;
  const sections = {
    overview: `<section class="metrics" id="metrics" aria-label="Key metrics"></section>
      <div class="analytics"><section class="card volume" id="volume"></section>
      <section class="card health" id="health"></section></div>
      <section class="card records">
        <div class="section-head"><h2>Active situations <span id="count"></span></h2>
          <button class="link" data-metric="active">View all ${icon('arrow', 16)}</button></div>
        <div id="table"></div>
      </section>`,
    situations: `<section class="card records"><div class="toolbar">${search}${statusFilter}${severityFilter}
      <span class="total" id="total"></span></div><div id="table"></div></section>`,
    events: `<section class="card records"><div class="toolbar">${search}${kindFilter}${outcomeFilter}
      <span class="total" id="total"></span></div><div id="table"></div></section>`,
    policies: `<p class="description">Set the threshold for each incoming signal. Changes apply to new events across all banks.</p>
      <section class="card records"><div id="table"></div></section>`
  };
  document.title = 'Banking Event Processing Platform · ' + pages[page][2];
  $('#nav').innerHTML = Object.entries(pages).map(([id, [glyph, title]]) =>
    `<a href="#${id}" ${id === page ? 'aria-current="page"' : ''}>${icon(glyph, 17)}${title}</a>`).join('');
  $('#main').innerHTML = `<div class="title-row"><h1>${pages[page][2]}</h1><div class="actions">
    ${page !== 'policies' ? bankFilter : ''}${['events', 'overview'].includes(page) ? range : ''}${simulate}
    </div></div>${sections[page]}`;
  $('#source').textContent = services ? 'Spring Boot · Local Kafka pipeline' :
    apiMode ? 'Local API · In-memory sandbox' : 'Simulated data · 5 fictional banks';
  updateLive();
  render();
}

const ranks = { critical: 0, high: 1, medium: 2 };
function healthCard(start, duration) {
  const rows = banks.map(b => {
    const situations = data.situations.filter(s => s.bank === b.id);
    const events = data.events.filter(e => e.bank === b.id);
    const firstObservation = Math.min(...events.map(e => Date.parse(e.timestamp)),
      ...situations.map(s => Date.parse(s.firstSeen)));
    const level = rows => rows.some(s => s.severity === 'critical') ? 'critical' :
      rows.length ? 'degraded' : 'healthy';
    const health = firstObservation <= now ? level(situations.filter(s => !s.resolvedAt)) : 'unknown';
    const bars = Array.from({ length: 28 }, (_, i) => {
      const t = start + (i + 1) * duration / 28;
      const severity = t < firstObservation ? 'unknown' : level(situations.filter(s =>
        Date.parse(s.firstSeen) <= t && (!s.resolvedAt || Date.parse(s.resolvedAt) > t)));
      return `<i class="${severity}"></i>`;
    });
    return `<button class="health-row ${bank === b.id ? 'chosen' : ''}" data-bank="${b.id}"
      aria-pressed="${bank === b.id}" title="Filter by ${b.name}">
      ${bankTag(b.id)}<span aria-hidden="true" class="bars">${bars.join('')}</span>
      <span class="health-text ${health}">${health === 'unknown' ? 'No data' : capital(health)}</span></button>`;
  });
  return `<div class="health-head"><h2>Bank health</h2><button class="icon-button" data-action="health" aria-label="About bank health">${icon('info', 16)}</button></div>
    <div class="health-list">${rows.join('')}</div>`;
}

function makeTable(columns, rows, emptyText, extra = '') {
  if (!rows.length) return `<div class="empty">${icon('filter', 25)}<strong>${emptyText}</strong>
    <span>${apiMode && !data.events.length ? 'Send a sample event to the local API.' : 'Try a different filter or simulate a new event.'}</span></div>`;
  return `<div class="table-scroll"><table class="${extra}"><thead><tr>
    ${columns.map(c => `<th>${c}</th>`).join('')}<th aria-label="Details"></th></tr></thead>
    <tbody>${rows.join('')}</tbody></table></div>`;
}

function situationTable(items) {
  const rows = items.map(s => `<tr data-situation="${s.id}">
    <td>${severity(s.severity)}</td>
    <td><button class="row-action" data-situation="${s.id}">${s.title}</button>
      <small>${esc(s.service)} <span>·</span> ${esc(s.region)}</small></td>
    <td>${bankTag(s.bank)}</td><td class="numeric">${number(s.eventCount)}</td>
    <td>${status(s.status)}</td><td class="muted" title="${s.firstSeen}">${age(s.firstSeen)} ago</td>
    <td>${icon('right', 16)}</td></tr>`);
  return makeTable(['Severity', 'Situation', 'Bank', 'Events', 'Status', 'First seen'], rows,
    page === 'overview' ? 'No active situations' : 'No matching situations', 'situations');
}

function eventTable(items) {
  const rows = items.map(e => `<tr data-event="${esc(e.eventId)}" data-tenant="${e.bank}">
    <td class="mono">${time(e.timestamp)}</td><td>${kind(e.kind)}</td><td>${bankTag(e.bank)}</td>
    <td><button class="row-action" data-event="${esc(e.eventId)}" data-tenant="${e.bank}">${esc(e.message)}</button>
      <small>${esc(e.service)} <span>·</span> ${esc(e.region)}</small></td>
    <td>${status(e.outcome)}</td><td>${icon('right', 16)}</td></tr>`);
  return makeTable(['Time (UTC)', 'Type', 'Bank', 'Signal', 'Outcome'], rows, 'No matching events', 'events');
}

function policyTable() {
  const rows = data.policies.map(p => `<tr data-policy="${p.id}">
    <td><button class="row-action" data-policy="${p.id}">${p.title}</button><small>${p.service}</small></td>
    <td>${kind(p.kind)}</td><td>${severity(p.severity)}</td>
    <td class="numeric">≥ ${unit(p.threshold, p.unit)}</td>
    <td>${status(p.enabled ? 'enabled' : 'disabled')}</td><td>${icon('edit', 16)}</td></tr>`);
  return makeTable(['Policy', 'Source', 'Severity', 'Threshold', 'Status'], rows, 'No policies', 'rules');
}

function paginated(items, draw) {
  offset = Math.min(offset, Math.floor(Math.max(0, items.length - 1) / limit) * limit);
  $('#total').textContent = number(items.length) + ' ' + page;
  const pager = items.length <= limit ? '' : `<div class="pager">
    <span>${number(offset + 1)}–${number(Math.min(offset + limit, items.length))} of ${number(items.length)}</span>
    <button class="secondary" data-step="-1" ${offset === 0 ? 'disabled' : ''}>Previous</button>
    <button class="secondary" data-step="1" ${offset + limit >= items.length ? 'disabled' : ''}>Next</button></div>`;
  return draw(items.slice(offset, offset + limit)) + pager;
}

function render(automatic = false) {
  if (!page) return;
  // Preserve keyboard focus and horizontal scroll across live table updates.
  const focused = automatic && $('#main button:focus-visible');
  const scrollLeft = $('.table-scroll')?.scrollLeft || 0;
  const duration = minutes * 60000;
  const start = now - duration;
  const byBank = e => !bank || e.bank === bank;
  const events = data.events.filter(e => byBank(e) && Date.parse(e.timestamp) >= start && Date.parse(e.timestamp) <= now);
  const situations = data.situations.filter(byBank).sort((a, b) =>
    Number(!!a.resolvedAt) - Number(!!b.resolvedAt) || ranks[a.severity] - ranks[b.severity] || b.firstSeen.localeCompare(a.firstSeen));
  const matches = (...fields) => fields.join(' ').toLowerCase().includes(filter.search?.toLowerCase().trim() || '');
  const table = $('#table');
  if (page === 'overview') {
    const active = situations.filter(s => !s.resolvedAt);
    $('#metrics').innerHTML = Charts.metrics(events, situations, start, duration);
    $('#volume').innerHTML = Charts.volume(events, start, duration);
    if (chartX !== null && $('.plot:hover')) Charts.point($('.plot'), chartX);
    $('#health').innerHTML = healthCard(start, duration);
    $('#count').textContent = active.length;
    table.innerHTML = situationTable(active.slice(0, 8));
  } else if (page === 'situations') {
    const results = situations.filter(s =>
      (!filter.status || filter.status === s.status || (filter.status === 'active' && !s.resolvedAt)) &&
      (!filter.severity || filter.severity === s.severity) &&
      matches(s.title, s.service, s.region, s.id, bankName(s.bank)));
    table.innerHTML = paginated(results, situationTable);
  } else if (page === 'events') {
    const results = events.filter(e =>
      (!filter.kind || filter.kind === e.kind) &&
      (!filter.outcome || filter.outcome === e.outcome || (filter.outcome === 'alerts' && e.situationId)) &&
      matches(e.message, e.service, e.eventId, e.region, e.situationId, bankName(e.bank)));
    table.innerHTML = paginated(results, eventTable);
  } else {
    table.innerHTML = policyTable();
  }
  if (scrollLeft && $('.table-scroll')) $('.table-scroll').scrollLeft = scrollLeft;
  if (focused && !focused.isConnected) {
    const [key, value] = Object.entries(focused.dataset)[0] || [];
    if (key) document.querySelector(`#main button[data-${key}="${CSS.escape(value)}"]`)?.focus({ preventScroll: true });
  }
}

// Dialogs capture a snapshot so incoming data never moves an action under the pointer.
const panel = $('#panel');
const closeButton = `<button class="icon-button" data-action="close" aria-label="Close">${icon('close', 21)}</button>`;

function modal(title, content, drawer = false) {
  panel.className = drawer ? 'drawer' : 'modal';
  panel.innerHTML = `<div class="dialog-head"><h2 id="panel-title">${title}</h2>${closeButton}</div>${content}`;
  if (!panel.open) panel.showModal();
  panel.scrollTop = 0;
  panel.querySelector('[data-action="close"]').focus({ preventScroll: true });
}

function details(fields) {
  return `<dl>${fields.map(([k,v]) => `<div><dt>${k}</dt><dd>${v}</dd></div>`).join('')}</dl>`;
}

function situationDetail(id) {
  const s = data.situations.find(item => item.id === id);
  if (!s) return toast('This situation is no longer retained.');
  const p = rule(s.policyId);
  const states = [[s.firstSeen, 'Situation opened'], [s.acknowledgedAt, 'Acknowledged'], [s.resolvedAt, 'Resolved']];
  modal(id, `<div class="drawer-body">
    <div class="tags">${severity(s.severity)}${status(s.status)}</div>
    <h3>${s.title}</h3>${bankTag(s.bank)}
    ${details([['Service', esc(s.service)], ['Region', esc(s.region)], ['Environment', esc(s.environment)],
      ['Current threshold', p.enabled ? '≥ ' + unit(p.threshold, p.unit) : 'Disabled'],
      ['Events grouped', number(s.eventCount)], ['Notification', esc(capital(s.deliveryStatus))]])}
    <h4>Activity</h4>
    <div class="activity">${states.filter(([t]) => t).map(([t,title]) =>
      `<div><i></i>${title}<time title="${t}">${time(t)} UTC</time></div>`).join('')}</div>
    <h4>Related events <span>${s.events.length} of ${s.eventCount}</span></h4>
    <div class="related">${s.events.map(e => `<button data-event="${esc(e.eventId)}" data-tenant="${e.bank}">
      <time>${time(e.timestamp)}</time><span>${esc(e.message)}</span>${icon('right', 15)}</button>`).join('')}</div>
    </div>
    ${s.resolvedAt ? '' : `<div class="dialog-actions">
      ${s.status === 'open' ? `<button class="primary" data-transition="acknowledge" data-id="${id}">${icon('eye',17)}Acknowledge</button>` : ''}
      <button class="${s.status === 'open' ? 'secondary' : 'primary'}" data-transition="resolve" data-id="${id}">${icon('resolved',17)}Resolve</button></div>`}`, true);
  if (services) {
    const activity = panel.querySelector('.activity');
    api('situations/' + id + '/audit').then(rows => {
      activity.innerHTML = rows.map(row => `<div><i></i><span>${esc(capital(row.action))} · ${esc(row.actor)}
        <small>Notification ${esc(row.deliveryStatus || 'pending')}</small></span>
        <time>${time(row.timestamp)} UTC</time></div>`).join('');
    }).catch(() => { activity.insertAdjacentHTML('beforeend', '<small>Audit history unavailable</small>'); });
  }
}

function eventDetail(id, tenant) {
  const sameEvent = e => e.bank === tenant && e.eventId === id;
  const e = data.events.find(sameEvent) || data.situations.flatMap(s => s.events).find(sameEvent);
  if (!e) return toast('This event is no longer retained.');
  const p = rule(e.policyId);
  modal('Event details', `<div class="drawer-body">
    <div class="tags">${kind(e.kind)}${status(e.outcome)}</div>
    <h3>${esc(e.message)}</h3>${bankTag(e.bank)}
    ${details([['Time (UTC)', time(e.timestamp)], ['Service', esc(e.service)], ['Policy', p.title],
      ['Recorded value', unit(e.value, p.unit)]])}
    <h4>Event record</h4><pre>${esc(JSON.stringify(e, null, 2))}</pre></div>
    ${e.situationId ? `<div class="dialog-actions"><button class="primary" data-situation="${e.situationId}">
      View ${e.situationId} ${icon('arrow', 16)}</button></div>` : ''}`, true);
}

function simulateDialog() {
  const dropdown = (id, label, items) => `<label>${label}<select id="${id}">${items.map(([key,title]) =>
    `<option value="${key}">${title}</option>`).join('')}</select></label>`;
  modal('Simulate event', `<form id="simulate">
    <div class="form-body">
    ${dropdown('simBank', 'Bank', banks.map(b => [b.id, b.name]))}
    ${dropdown('simRule', 'Signal', data.policies.map(p => [p.id, p.title]))}
    <div class="pair"><label><span id="valueLabel">Value</span><input type="number" id="value" required min="0" step="any"></label>
      ${dropdown('repeat', 'Send', [['1', 'Single event'], ['12', 'Burst of 12']])}</div>
    <p id="preview" aria-live="polite"></p></div>
    <div class="dialog-actions"><button type="button" class="secondary" data-action="close">Cancel</button>
      <button class="primary">${icon('zap', 16)}Send event</button></div></form>`);
  $('#simBank').value = bank || 'harbor';
  preview(true);
}

function preview(reset = false) {
  const p = rule($('#simRule').value);
  if (reset) {
    const suggested = Math.ceil(p.threshold * 1.5);
    $('#value').value = p.unit === '%' ? Math.max(p.threshold, Math.min(100, suggested)) : suggested;
    $('#valueLabel').textContent = 'Value (' + p.unit + ')';
  }
  const matched = p.enabled && $('#value').valueAsNumber >= p.threshold;
  const condition = p.enabled ? `Threshold ≥ ${unit(p.threshold, p.unit)}.` : 'This policy is disabled.';
  $('#preview').textContent = condition + (matched ?
    ` This will trigger ${p.severity} alerts. Matching events within five minutes share a situation.` :
    ' The event will appear as filtered in the event stream.');
}

function policyDialog(id) {
  const p = rule(id);
  modal('Edit policy', `<form id="policy" data-id="${id}" data-version="${p.version || 0}"><div class="form-body">
    <div class="tags">${severity(p.severity)}${kind(p.kind)}</div><h3>${p.title}</h3>
    <label>Alert at or above (${p.unit})<input type="number" id="threshold" step="any" min="0" value="${p.threshold}" required></label>
    <label class="checkbox"><input id="enabled" type="checkbox" ${p.enabled ? 'checked' : ''}>Enable policy</label>
    <p>Only new events are evaluated against this rule. Existing situations keep their status.</p>
    <p role="alert" class="form-error"></p></div>
    <div class="dialog-actions"><button type="button" class="secondary" data-action="close">Cancel</button>
      <button class="primary">Save changes</button></div></form>`);
}

function login() {
  modal('Connect to Banking Event Processing Platform', `<form id="login"><div class="form-body">
    <p>Use the value of <b>OPERATOR_TOKEN</b> from the local .env file. To edit policies, use <b>ADMIN_TOKEN</b> instead.</p>
    <label>Access token<input type="password" id="token" required autocomplete="off" spellcheck="false"></label>
    <p>Credentials stay in memory until you reload this page.</p>
    <p role="alert" class="form-error"></p></div>
    <div class="dialog-actions"><button class="primary">Connect</button></div></form>`);
  panel.querySelector('.icon-button').remove();
  $('#token').focus();
}

function help(health) {
  const intro = services ? `<p>This dashboard reads the local Spring Boot services. To send synthetic observations from five banks through Kafka, run this command from the repository folder.</p>
    <pre>node tools/replay.js</pre><p>Use an operator token to review situations and an admin token to change thresholds. Reload to sign out.</p>`
    : apiMode ? `<p>Start a second terminal in the repository folder and run this sample client.</p>
    <pre>node server/replay.js</pre><p>This view polls the local API every two seconds. Pausing stops the display from refreshing. The server continues to receive events until you shut it down.</p>`
    : `<p>Five fictional banks send telemetry, error logs and system logs. Try <b>Simulate event</b> with a burst of 12 to see how the platform groups them.</p>
    <p>Open a situation, inspect its related events, then acknowledge and resolve it. Change a threshold in <b>Policies</b> to test a different outcome.</p>`;
  const info = `<p>Each bar shows the most severe active situation at one point in the selected time range. The label shows the bank’s current state.</p>
    <ul><li><b class="critical">Critical</b> · An unresolved critical situation</li>
    <li><b class="degraded">Degraded</b> · Other unresolved situations</li>
    <li><b class="healthy">Healthy</b> · No unresolved situations</li></ul>
    <p>Gray marks time before the first observation. Select a bank to filter the dashboard. Select it again to show all banks.</p>`;
  modal(health ? 'Bank health' : apiMode ? 'Local API guide' : 'About this demo',
    `<div class="guide">${health ? info : intro + `<p>The time filter applies to event counts and charts. Active and critical counts include all unresolved situations. No notifications leave this sandbox.</p>`}</div>
    <div class="dialog-actions">${!health && !apiMode ? `<button class="secondary" data-action="reset">${icon('rotate', 16)}Reset demo</button>` : ''}
      <button class="primary" data-action="close">Got it</button></div>`);
}

panel.addEventListener('submit', async event => {
  event.preventDefault();
  const form = event.target;
  try {
    if (form.id === 'login') {
      accessToken = $('#token').value.trim();
      try {
        data = await loadSnapshot();
      } catch (error) {
        accessToken = '';
        throw error;
      }
      $('#token').value = '';
      panel.close();
      now = Date.now();
      render();
    } else if (form.id === 'simulate') {
      const count = Number($('#repeat').value);
      bank = bank && bank !== $('#simBank').value ? '' : bank;
      const recipient = demo.simulate($('#simBank').value, $('#simRule').value, $('#value').valueAsNumber, count, Date.now());
      panel.close();
      await refresh();
      if ($('#bank')) $('#bank').value = bank;
      if (recipient.situationId) situationDetail(recipient.situationId);
      else {
        go('events', { outcome: 'filtered' });
        toast('Below threshold or disabled · ' + count + ' filtered');
      }
    } else {
      const id = form.dataset.id;
      const changes = { threshold: $('#threshold').valueAsNumber, enabled: $('#enabled').checked };
      if (services) changes.version = Number(form.dataset.version);
      if (apiMode) await api('policies/' + id, 'PATCH', changes);
      else demo.engine.setPolicy(id, changes);
      panel.close();
      await refresh();
      toast('Policy saved');
    }
  } catch (error) {
    const note = form.querySelector('.form-error');
    if (note) note.textContent = error.message;
    else toast(error.message);
  }
});

function go(destination, filters = {}) {
  page = destination;
  offset = 0;
  filter = filters;
  if (location.hash !== '#' + page) history.pushState(null, '', '#' + page);
  shell();
  window.scrollTo(0, 0);
}

function route() {
  const hash = location.hash.slice(1);
  if (panel.open && !$('#login')) panel.close();
  page = Object.hasOwn(pages, hash) ? hash : 'overview';
  filter = {};
  offset = 0;
  shell();
  window.scrollTo(0, 0);
}

document.addEventListener('click', async event => {
  const target = event.target.closest('button, tr[data-situation], tr[data-event], tr[data-policy]');
  if (!target) return;
  const d = target.dataset;
  if (d.situation) return situationDetail(d.situation);
  if (d.event) return eventDetail(d.event, d.tenant);
  if (d.policy) return policyDialog(d.policy);
  if (d.transition) {
    try {
      target.disabled = true;
      if (apiMode) await api('situations/' + d.id + '/' + d.transition, 'POST');
      else demo.transition(d.id, d.transition, Date.now());
      await refresh();
      if (d.transition === 'resolve') {
        panel.close();
        toast(d.id + ' resolved');
      } else situationDetail(d.id);
    } catch (error) {
      panel.close();
      await refresh();
      toast(error.message);
    }
  }
  if (d.bank) {
    bank = bank === d.bank ? '' : d.bank;
    $('#bank').value = bank;
    render();
  }
  if (d.metric) {
    const metrics = { events: ['events'], alerts: ['events', { outcome: 'alerts' }],
      active: ['situations', { status: 'active' }], critical: ['situations', { status: 'active', severity: 'critical' }] };
    go(...metrics[d.metric]);
  }
  if (d.legend) {
    Charts.toggle(d.legend);
    render();
    $(`[data-legend="${d.legend}"]`).focus({ preventScroll: true });
  }
  if (d.step) {
    offset += Number(d.step) * limit;
    render();
    window.scrollTo(0, 0);
  }
  switch (d.action) {
    case 'close': panel.close(); break;
    case 'pause':
      paused = !paused;
      updateLive();
      if (!paused) refresh();
      break;
    case 'help': help(false); break;
    case 'health': help(true); break;
    case 'simulate': simulateDialog(); break;
    case 'reset': location.reload(); break;
  }
});

document.addEventListener('change', e => {
  const el = e.target;
  if (el.id === 'simRule') return preview(true);
  if (el.id === 'range') minutes = Number(el.value);
  else if (el.id === 'bank') bank = el.value;
  else if (['kind', 'outcome', 'severity', 'status'].includes(el.id)) filter[el.id] = el.value;
  else return;
  offset = 0;
  render();
});
document.addEventListener('input', e => {
  if (e.target.id === 'value') preview();
  if (e.target.id === 'search') {
    filter.search = e.target.value;
    offset = 0;
    render();
  }
});

$('#main').addEventListener('pointermove', e => {
  const plot = e.target.closest('.plot');
  if (plot) {
    chartX = e.clientX;
    Charts.point(plot, chartX);
  }
});
$('#main').addEventListener('pointerout', e => {
  const plot = e.target.closest('.plot');
  if (plot && !plot.contains(e.relatedTarget)) {
    chartX = null;
    plot.querySelector('.cursor').hidden = true;
    plot.querySelector('.chart-tip').hidden = true;
  }
});
panel.addEventListener('click', e => {
  const box = panel.getBoundingClientRect();
  if (!$('#login') && e.target === panel && (e.clientX < box.left || e.clientX > box.right || e.clientY < box.top || e.clientY > box.bottom)) panel.close();
});
panel.addEventListener('cancel', e => { if ($('#login')) e.preventDefault(); });

$('#help').innerHTML = icon('help', 20);
window.addEventListener('hashchange', route);
route();
if (services) login();
else refresh();
setInterval(() => {
  if (paused || document.hidden) return;
  if (demo) demo.tick(Date.now());
  // Keep inspected records and historical pages stable as new events arrive.
  if (panel.open || offset > 0) return;
  refresh(true);
}, 2000);
