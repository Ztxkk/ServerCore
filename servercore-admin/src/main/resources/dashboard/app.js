import { drawChart } from './charts.js';

// ---- small helpers

const $ = selector => document.querySelector(selector);
const SVG = 'http://www.w3.org/2000/svg';

/** Creates an element. Text always becomes a text node, so names from the network cannot inject markup. */
function h(tag, props, ...children) {
  const element = document.createElement(tag);
  for (const [name, value] of Object.entries(props ?? {})) {
    if (value === undefined || value === null || value === false) continue;
    if (name.startsWith('on') || name === 'chart') element[name] = value;
    else if (name === 'width%') element.style.width = `${value}%`;
    else element.setAttribute(name, value === true ? '' : value);
  }
  element.append(...children.flat(3).filter(child => child !== null && child !== undefined && child !== false));
  return element;
}

function icon(id) {
  const svg = document.createElementNS(SVG, 'svg');
  svg.setAttribute('aria-hidden', 'true');
  const use = document.createElementNS(SVG, 'use');
  use.setAttribute('href', `#${id}`);
  svg.append(use);
  return svg;
}

/** Changes an existing tree into a new one and keeps focus, hover and what the user has typed. */
function morph(from, to) {
  if (from.nodeType !== to.nodeType || from.nodeName !== to.nodeName || from.dataset?.key !== to.dataset?.key) {
    from.replaceWith(to);
    return;
  }
  if (from.nodeType !== Node.ELEMENT_NODE) {
    if (from.data !== to.data) from.data = to.data;
    return;
  }
  morphAttributes(from, to);
  if (to.chart) {
    from.chart = to.chart;
    return; // Draws its own content.
  }
  morphChildren(from, to);
}

function morphAttributes(from, to) {
  for (const { name } of [...from.attributes]) if (name !== 'style' && name !== 'open' && !to.hasAttribute(name)) from.removeAttribute(name);
  for (const { name, value } of to.attributes) if (name !== 'style' && from.getAttribute(name) !== value) from.setAttribute(name, value);
  if (from.style.cssText !== to.style.cssText) from.style.cssText = to.style.cssText;
  for (const handler of ['onclick', 'onsubmit', 'onchange']) from[handler] = to[handler];
}

function morphChildren(from, to) {
  const before = [...from.childNodes].filter(node => !node.classList?.contains('lines'));
  const after = [...to.childNodes];
  after.forEach((node, index) => (before[index] ? morph(before[index], node) : from.append(node)));
  before.slice(after.length).forEach(node => node.remove());
}

const number = new Intl.NumberFormat('en');
const compact = new Intl.NumberFormat('en', { notation: 'compact', maximumFractionDigits: 1 });
const decimal = new Intl.NumberFormat('en', { maximumFractionDigits: 1 });
const count = value => (value < 10_000 ? number.format(Math.round(value)) : compact.format(value));
const tps = value => value.toFixed(1);
const percent = value => `${Math.round(value * 100)}%`;
const rate = value => (value < 100 ? decimal.format(value) : count(value));
const milliseconds = value => `${value < 10 ? value.toFixed(1) : Math.round(value)} ms`;

function bytes(value) {
  const unit = value >= 2 ** 30 ? [2 ** 30, 'GB'] : [2 ** 20, 'MB'];
  return `${decimal.format(value / unit[0])} ${unit[1]}`;
}

function duration(seconds) {
  const units = [[86400, 'd'], [3600, 'h'], [60, 'min'], [1, 's']];
  const first = units.findIndex(([size]) => seconds >= size);
  if (first < 0) return '0 s';
  const [[size, unit], next] = [units[first], units[first + 1]];
  const rest = next && unit !== 'min' ? Math.floor(seconds % size / next[0]) : 0;
  return `${Math.floor(seconds / size)} ${unit}${rest ? ` ${rest} ${next[1]}` : ''}`;
}

const since = time => duration(Math.max(0, (now() - Date.parse(time)) / 1000));
const dateTime = new Intl.DateTimeFormat('en-GB', { day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit', second: '2-digit' });
const timeOfDay = new Intl.DateTimeFormat('en-GB', { hour: '2-digit', minute: '2-digit', second: '2-digit' });

function when(time) {
  const date = new Date(time);
  const today = new Date(now()).toDateString() === date.toDateString();
  return h('time', { datetime: date.toISOString(), title: dateTime.format(date) }, (today ? timeOfDay : dateTime).format(date));
}

// ---- data

let session = null;
let clockOffset = 0;
/** Results by API path: value, error, time of the last answer. */
let cache = new Map();
/** Paths that the visible page uses, with the time after which they are read again. */
let needs = new Map();
let unreachableSince = null;

const now = () => Date.now() + clockOffset;

/** Owners see networks that they have linked, instead of the network of this installation. */
const isOwner = () => session?.role === 'OWNER';
let network = null;
/** Whether people can link their own networks here. */
let registration = false;
const linkCode = () => /^#\/link\/([a-z0-9-]{14})$/i.exec(location.hash)?.[1];
const linkCommand = () => h('code', { class: 'command' }, `servercore link ${location.origin}`);

/** Adds the selected network to requests that are about one network. */
function scoped(path) {
  return isOwner() && network && /^(overview|health|history|events)/.test(path) ? `${path}${path.includes('?') ? '&' : '?'}network=${network}` : path;
}

class ApiError extends Error {
  constructor(status, message) {
    super(message);
    this.status = status;
  }
}

async function api(path, options = {}) {
  let response;
  try {
    response = await fetch(`/api/v1/${scoped(path)}`, { ...options, signal: AbortSignal.timeout(15_000),
      headers: { ...(options.body && { 'Content-Type': 'application/json' }), ...(session && { 'X-CSRF-Token': session.csrfToken }) } });
  } catch {
    throw new ApiError(0, 'The administration service cannot be reached');
  }
  const text = await response.text();
  let body = null;
  try {
    body = text ? JSON.parse(text) : null;
  } catch {
    // A proxy in between answered with a page of its own.
  }
  if (!response.ok) throw new ApiError(response.status, body?.message ?? `The service answered with status ${response.status}`);
  return body;
}

/** Declares that the page shows this path, and returns what is known about it. */
function use(path, maxAge) {
  needs.set(path, maxAge);
  return cache.get(path) ?? {};
}

async function load(path) {
  const loaded = cache;
  const entry = cache.get(path) ?? {};
  entry.loading = true;
  cache.set(path, entry);
  try {
    entry.value = await api(path);
    entry.error = null;
    entry.loadedAt = Date.now();
    unreachableSince = null;
    if (path === 'overview') clockOffset = Date.parse(entry.value.now) - Date.now();
  } catch (error) {
    if (error.status === 401 && session) {
      showLogin('Your session has ended. Log in again.');
      return;
    }
    if (error.status === 0) unreachableSince ??= Date.now();
    entry.error = error;
  }
  entry.checkedAt = Date.now();
  entry.loading = false;
  if (cache !== loaded) return; // Another network was selected in the meantime.
  if (session) draw();
}

function refresh() {
  if (!session || document.hidden) return;
  for (const [path, maxAge] of needs) {
    const entry = cache.get(path);
    if (!entry?.loading && !(Date.now() - (entry?.checkedAt ?? 0) < maxAge)) load(path);
  }
}

const ORDER = ['VELOCITY', 'PAPER', 'FOLIA', 'STANDALONE'];
const byRole = (a, b) => Math.min(ORDER.indexOf(a.platform), 1) - Math.min(ORDER.indexOf(b.platform), 1) || (a.platform === 'STANDALONE') - (b.platform === 'STANDALONE');
/** Proxies first, then game servers, then services. */
const servers = () => (use('overview', 5_000).value?.servers ?? []).toSorted(byRole);
const isBackend = server => server.platform === 'PAPER' || server.platform === 'FOLIA';
const isAlive = server => !['OFFLINE', 'UNAVAILABLE'].includes(server.status);
const sum = values => values.reduce((total, value) => total + value, 0);

// ---- parts of pages

const STATUS = {
  ONLINE: ['good', 'Online'], STARTING: ['busy', 'Starting'], STOPPING: ['busy', 'Stopping'], MAINTENANCE: ['warning', 'Maintenance'],
  OFFLINE: ['off', 'Offline'], UNAVAILABLE: ['critical', 'Unavailable'],
};
const PLATFORM = { VELOCITY: 'Velocity', PAPER: 'Paper', FOLIA: 'Folia', STANDALONE: 'Service' };

function badge(kind, text) {
  return h('span', { class: `status ${kind}` }, icon(`s-${kind}`), text);
}
const status = server => badge(...STATUS[server.status]);
const statusName = name => (name ? STATUS[name]?.[1] ?? name : 'unknown');

function facts(entries, quiet) {
  return h('dl', { class: quiet ? 'facts quiet' : 'facts' }, entries.filter(Boolean).map(([label, value, detail]) =>
    h('div', null, h('dt', null, label), h('dd', null, value ?? '–', detail && h('small', { class: 'muted' }, ` ${detail}`)))));
}

function head(title, ...right) {
  return h('div', { class: 'head' }, h('h1', null, title), ...right);
}

const serverLink = id => h('a', { href: `#/servers/${encodeURIComponent(id)}` }, id);

/** Shows a skeleton, an error or the content, depending on what is known. */
function content(entry, render) {
  if (entry.value !== undefined) return render(entry.value);
  if (entry.error) return h('p', { class: 'empty', role: 'alert' }, h('strong', null, 'This part cannot be shown'), `${entry.error.message}. It is tried again automatically.`);
  return h('div', { class: 'skeleton', 'aria-label': 'Loading' });
}

function chartPanel(title, entry, spec) {
  return h('section', { class: 'panel', 'data-key': title },
    h('div', { class: 'head' }, h('h2', null, title), spec.legend && h('div', { class: 'legend' }, spec.legend.map((name, i) => h('span', null, h('span', { class: `key series-${i + 1}` }), name)))),
    content(entry, data => h('div', { class: 'chart', chart: { label: `${title}, last ${PERIODS[period()]}`, data, ...spec, series: spec.series(data) } })));
}

const PERIODS = { '1h': 'hour', '8h': '8 hours', '24h': '24 hours', '7d': '7 days', '30d': '30 days' };
const period = () => (route().query.get('period') in PERIODS ? route().query.get('period') : '8h');
const history = () => use(`history?period=${period()}`, 30_000);

function periodPicker() {
  return h('div', { class: 'segments', role: 'group', 'aria-label': 'Period of the charts' }, Object.keys(PERIODS).map(name =>
    h('a', { href: `#${route().path}?period=${name}`, 'aria-current': name === period() && 'true', 'aria-label': `Last ${PERIODS[name]}` }, name)));
}

/** Adds one value of several servers up. */
function total(data, column, ids) {
  const sums = new Map();
  for (const id of ids) {
    for (const point of data.servers[id] ?? []) {
      if (point[column] !== null) sums.set(point[0], (sums.get(point[0]) ?? 0) + point[column]);
    }
  }
  return [...sums].sort((a, b) => a[0] - b[0]);
}

/** Servers that are gone from the registry are still part of the past. Only known proxies are left out. */
function backendIds(data) {
  const others = new Set(servers().filter(server => !isBackend(server)).map(server => server.id));
  return Object.keys(data.servers).filter(id => !others.has(id));
}

function eventText(event) {
  const player = event.playerName && h('a', { href: `#/players?name=${event.player}` }, event.playerName);
  const server = event.server ? serverLink(event.server) : 'an unknown server';
  switch (event.kind) {
    case 'SERVER_STATUS': return [server, event.from ? ` changed from ${statusName(event.from).toLowerCase()} to ${statusName(event.to).toLowerCase()}` : ` is ${statusName(event.to).toLowerCase()}`];
    case 'PLAYER_CONNECTED': return [player, ' joined on ', server];
    case 'PLAYER_SWITCHED': return event.from ? [player, ' moved from ', serverLink(event.from), ' to ', server] : [player, ' reached ', server];
    case 'PLAYER_DISCONNECTED': return [player, ' left from ', server];
    case 'MAINTENANCE_ON': return [`${event.user} started maintenance on `, server];
    case 'MAINTENANCE_OFF': return [`${event.user} ended maintenance on `, server];
    case 'LOGIN': return [`${event.user} logged in to the dashboard`];
    default: return [event.kind];
  }
}

function eventTable(events) {
  return h('table', { class: 'events' }, h('tbody', null, events.map(event => h('tr', { 'data-key': event.id }, h('td', null, when(event.at)), h('td', null, eventText(event))))));
}

function maintenanceButton(server) {
  if (session.role !== 'OPERATOR' || server.platform === 'STANDALONE') return null;
  const busy = changing.has(server.id);
  const label = busy ? 'Changing…' : server.maintenance ? 'End maintenance' : 'Start maintenance';
  return h('button', { disabled: busy, 'aria-label': `${label}: ${server.id}`, onclick: () => setMaintenance(server.id, !server.maintenance) }, label);
}

const changing = new Set();

async function setMaintenance(id, enabled) {
  changing.add(id);
  draw();
  try {
    const server = await api(`servers/${encodeURIComponent(id)}/maintenance`, { method: 'PUT', body: JSON.stringify({ enabled }) });
    const overview = cache.get('overview')?.value;
    if (overview) overview.servers = overview.servers.map(old => (old.id === id ? server : old));
    toast(enabled ? `${id} is in maintenance. New players are turned away, players on the server stay.` : `${id} accepts players again.`);
  } catch (error) {
    if (error.status === 401) {
      showLogin('Your session has ended. Log in again.');
      return;
    }
    toast(`The maintenance mode of ${id} was not changed. ${error.message}.`);
  } finally {
    changing.delete(id);
  }
  draw();
}

let toastTimer;
function toast(text) {
  $('#toast').textContent = text;
  $('#toast').classList.add('show');
  clearTimeout(toastTimer);
  toastTimer = setTimeout(() => $('#toast').classList.remove('show'), 6_000);
}

// ---- pages

function problems(list, health) {
  const found = [];
  for (const component of health?.components ?? []) {
    if (!component.healthy) found.push(['critical', [h('a', { href: '#/health' }, COMPONENT[component.name] ?? component.name), `: ${component.detail}`]]);
  }
  for (const server of list) {
    if (server.status === 'UNAVAILABLE') found.push(['critical', [serverLink(server.id), ` does not answer. Its last sign of life was ${since(server.lastHeartbeat)} ago.`]]);
    if (server.status === 'ONLINE' && server.metrics.tps < 18) found.push(['warning', [serverLink(server.id), ` runs at ${tps(server.metrics.tps)} instead of 20 ticks per second.`]]);
    if (server.status === 'MAINTENANCE') found.push(['warning', [serverLink(server.id), ' is in maintenance and turns new players away.']]);
  }
  return h('section', { class: 'panel', 'aria-label': 'State of the network' }, found.length
    ? h('ul', { class: 'problems' }, found.map(([kind, text]) => h('li', { class: kind }, icon(`s-${kind}`), h('span', null, text))))
    : badge('good', 'Everything works'));
}

function node(server) {
  return h('a', { class: 'node', href: `#/servers/${encodeURIComponent(server.id)}`, 'data-id': server.id, 'data-key': server.id, 'data-live': isAlive(server) && 'yes' },
    h('b', null, server.name), h('span', null, server.address ?? PLATFORM[server.platform]),
    h('span', { class: 'status' }, h('span', { class: STATUS[server.status][0] }, icon(`s-${STATUS[server.status][0]}`), STATUS[server.status][1]),
      h('span', { class: 'muted' }, server.maxPlayers > 0 ? `${count(server.playerCount)}/${count(server.maxPlayers)}` : count(server.playerCount))));
}

function noServers() {
  if (isOwner()) return linkHelp('No servers yet');
  return h('p', { class: 'empty' }, h('strong', null, 'No game servers yet'),
    'Install the ServerCore plugin on Velocity, Paper or Folia and use the same network name, Redis server and secret as this service. Servers appear here within seconds.');
}

function linkHelp(title) {
  return h('div', { class: 'empty' }, h('strong', null, title), 'Type this into the console of one server with the ServerCore plugin, best on the proxy. On Velocity the command starts with servercore-proxy. It covers all servers of the network.',
    linkCommand(), 'The console shows an address. Open it to connect the network to your account.');
}

function overviewPage() {
  const overview = use('overview', 5_000);
  const health = use('health', 10_000);
  const chart = history();
  const events = use('events?limit=8', 10_000);
  return [head('Overview', periodPicker()), content(overview, ({ servers: all }) => {
    const backends = all.filter(isBackend);
    const proxies = all.filter(server => server.platform === 'VELOCITY');
    const alive = backends.filter(isAlive);
    const slowest = alive.filter(server => server.metrics.tps !== undefined).sort((a, b) => a.metrics.tps - b.metrics.tps)[0];
    const messages = chart.value && total(chart.value, 5, Object.keys(chart.value.servers)).at(-1)?.[1];
    if (!backends.length && !proxies.length) return h('div', { class: 'panel' }, noServers());
    return [
      problems(all, health.value),
      facts([
        ['Players', count(sum(backends.map(server => server.playerCount))), `of ${count(sum(alive.map(server => Math.max(0, server.maxPlayers))))}`],
        ['Game servers', count(alive.length), `of ${count(backends.length)} running`],
        proxies.length && ['Proxies', count(proxies.filter(isAlive).length), `of ${count(proxies.length)} running`],
        slowest && ['Lowest TPS', tps(slowest.metrics.tps), `on ${slowest.id}`],
        messages !== undefined && ['Messages sent', rate(messages), 'per second'],
      ]),
      h('section', { class: 'panel', 'data-key': 'topology' }, h('h2', null, 'Network'), h('div', { class: 'topology' },
        proxies.length > 0 && h('div', { class: 'tier proxies' }, proxies.map(node)), h('div', { class: 'tier backends' }, backends.map(node)))),
      h('div', { class: 'columns wide-left' },
        chartPanel('Players online', chart, { series: data => [{ name: 'Players', points: total(data, 1, backendIds(data)) }], format: count, height: 230 }),
        h('section', { class: 'panel' }, h('h2', null, 'Players by server'), distribution(backends))),
      h('section', { class: 'panel flush' }, h('div', { class: 'head' }, h('h2', null, 'Latest events'), h('a', { href: '#/events' }, 'All events')),
        content(events, value => (value.events.length ? eventTable(value.events) : noEvents()))),
    ];
  })];
}

function distribution(backends) {
  const most = Math.max(1, ...backends.map(server => server.playerCount));
  const sorted = backends.filter(isAlive).sort((a, b) => b.playerCount - a.playerCount || a.id.localeCompare(b.id));
  return sorted.length ? h('ul', { class: 'bars' }, sorted.map(server => h('li', { 'data-key': server.id }, h('b', { title: server.id }, serverLink(server.id)),
    h('span', { class: 'track' }, h('div', { class: server.playerCount ? 'fill' : 'fill zero', 'width%': server.playerCount / most * 100 })),
    h('span', { class: 'num' }, count(server.playerCount)))))
    : h('p', { class: 'empty' }, 'No game server is running.');
}

function serversPage() {
  const all = servers();
  return [head('Servers'), h('section', { class: 'panel flush' }, content(use('overview', 5_000), () => h('div', null, !all.some(server => server.platform !== 'STANDALONE') && noServers(),
    h('table', null,
      h('thead', null, h('tr', null, h('th', null, 'Server'), h('th', null, 'Status'), h('th', { class: 'num' }, 'Players'), h('th', { class: 'num medium' }, 'TPS'),
        h('th', { class: 'num wide' }, 'Memory'), h('th', { class: 'num wide' }, 'CPU'), h('th', { class: 'num medium' }, 'Running for'), h('th', { class: 'medium' }))),
      h('tbody', null, all.map(server => h('tr', { 'data-key': server.id },
        h('td', null, h('div', { class: 'name' }, serverLink(server.id), h('small', null, server.name === server.id ? PLATFORM[server.platform] : `${server.name}, ${PLATFORM[server.platform]}`))),
        h('td', null, status(server)),
        h('td', { class: 'num' }, server.platform === 'STANDALONE' ? '–' : server.maxPlayers > 0 ? `${count(server.playerCount)} / ${count(server.maxPlayers)}` : count(server.playerCount)),
        h('td', { class: 'num medium' }, metric(server, 'tps', tps)),
        h('td', { class: 'num wide' }, metric(server, 'memory.used', bytes)),
        h('td', { class: 'num wide' }, metric(server, 'cpu.load', percent)),
        h('td', { class: 'num medium' }, isAlive(server) ? since(server.startedAt) : '–'),
        h('td', { class: 'action medium' }, maintenanceButton(server)))))))))];
}

const metric = (server, name, format) => (isAlive(server) && server.metrics[name] !== undefined ? format(server.metrics[name]) : '–');

function serverPage(id) {
  const overview = use('overview', 5_000);
  const chart = history();
  const events = use(`events?limit=15&server=${encodeURIComponent(id)}`, 10_000);
  const series = (column, name) => data => [{ name, points: (data.servers[id] ?? []).map(point => [point[0], point[column]]) }];
  return content(overview, ({ servers: all }) => {
    const server = all.find(candidate => candidate.id === id);
    if (!server) return [head(id), h('div', { class: 'panel' }, h('p', { class: 'empty' }, h('strong', null, 'This server is not in the network'), 'It has never joined, or it was offline for so long that the network has forgotten it. ', h('a', { href: '#/servers' }, 'Show all servers')))];
    const plays = server.platform !== 'STANDALONE';
    return [
      head(server.name, status(server), h('div', { class: 'head' }, periodPicker(), maintenanceButton(server))),
      facts([
        plays && ['Players', count(server.playerCount), server.maxPlayers > 0 && `of ${count(server.maxPlayers)}`],
        isBackend(server) && ['TPS', metric(server, 'tps', tps), server.platform === 'FOLIA' && 'slowest region'],
        ['Memory', metric(server, 'memory.used', bytes), isAlive(server) && server.metrics['memory.max'] && `of ${bytes(server.metrics['memory.max'])}`],
        ['CPU', metric(server, 'cpu.load', percent)],
        [isAlive(server) ? 'Running for' : 'Last seen', isAlive(server) ? since(server.startedAt) : `${since(server.lastHeartbeat)} ago`],
      ]),
      server.maintenance && h('p', { class: 'muted' }, 'Maintenance is on. Proxies turn new players away unless they have the permission servercore.bypass.maintenance.'),
      h('div', { class: 'columns' },
        plays && chartPanel('Players', chart, { series: series(1, 'Players'), format: count }),
        isBackend(server) && chartPanel('Ticks per second', chart, { series: series(2, 'TPS'), format: tps, max: 20 }),
        chartPanel('CPU load', chart, { series: series(3, 'CPU'), format: percent, max: 1 }),
        chartPanel('Memory used', chart, { series: series(4, 'Memory'), format: bytes, max: server.metrics['memory.max'] })),
      h('section', { class: 'panel' }, h('h2', null, 'Details'), facts([
        ['ID', server.id], ['Type', PLATFORM[server.platform]], server.address && ['Address', server.address],
        ['Last heartbeat', when(server.lastHeartbeat)], ...Object.entries(server.metadata).sort().map(([key, value]) => [key, value]),
      ], true)),
      h('section', { class: 'panel flush' }, h('h2', null, 'Events on this server'), content(events, value => (value.events.length ? eventTable(value.events) : noEvents()))),
    ];
  });
}

const noEvents = () => h('p', { class: 'empty' }, `No events yet. They are recorded while ${isOwner() ? 'your network reports to this dashboard' : 'the administration service is running'}.`);

function playersPage() {
  const name = route().query.get('name');
  const form = h('form', { class: 'filters', onsubmit: event => {
    event.preventDefault();
    const text = new FormData(event.target).get('name').trim();
    if (text) location.hash = `#/players?name=${encodeURIComponent(text)}`;
  } }, h('label', null, 'Name or UUID', h('input', { name: 'name', type: 'search', autocomplete: 'off', spellcheck: 'false', maxlength: 36, required: true, value: name ?? '' })), h('button', { class: 'primary' }, 'Find player'));
  const online = servers().filter(isBackend).filter(isAlive);
  return [head('Players'), form, name
    ? playerDetails(use(`players/${encodeURIComponent(name)}`, 15_000), name)
    : h('section', { class: 'panel' }, h('h2', null, 'Players by server'), distribution(online))];
}

function playerDetails(entry, name) {
  if (entry.error?.status === 404) return h('div', { class: 'panel' }, h('p', { class: 'empty' }, h('strong', null, `No player “${name}” has joined the network`), 'Check the spelling. Players are found by their latest name or their UUID.'));
  return content(entry, ({ profile, session: current, history: visits }) => [
    h('section', { class: 'panel', 'data-key': profile.uuid }, h('div', { class: 'head' }, h('h2', null, profile.name), current ? badge('good', 'Online') : badge('off', 'Offline')), facts([
      current ? ['Playing on', current.server ? serverLink(current.server) : 'joining'] : ['Last server', profile.lastServer ? serverLink(profile.lastServer) : 'unknown'],
      current ? ['Connected for', since(current.connectedAt)] : ['Last seen', when(profile.lastSeen)],
      current?.proxy && ['Proxy', serverLink(current.proxy)], ['First seen', when(profile.firstSeen)], ['UUID', h('code', null, profile.uuid)],
    ], true)),
    h('section', { class: 'panel flush', 'data-key': 'visits' }, h('h2', null, `Latest ${visits.length === 1 ? 'visit' : `${visits.length} visits`}`), h('table', null,
      h('thead', null, h('tr', null, h('th', null, 'Joined'), h('th', null, 'Stayed'), h('th', null, 'Last server'), h('th', { class: 'medium' }, 'Proxy'), h('th', { class: 'medium' }, 'Name used'))),
      h('tbody', null, visits.map(visit => h('tr', { 'data-key': visit.sessionId }, h('td', null, when(visit.connectedAt)),
        h('td', null, visit.endedAt ? duration((Date.parse(visit.endedAt) - Date.parse(visit.connectedAt)) / 1000) : 'still online'),
        h('td', null, visit.lastServer ? serverLink(visit.lastServer) : '–'), h('td', { class: 'medium' }, visit.proxy ? serverLink(visit.proxy) : '–'), h('td', { class: 'medium' }, visit.name))))))]);
}

const COUNTERS = [['messaging.published', 'Sent'], ['messaging.handled', 'Handled'], ['messaging.retried', 'Retried'], ['messaging.handler-failed', 'Failed'],
  ['messaging.dead-lettered', 'Given up'], ['messaging.dropped', 'Dropped'], ['messaging.rejected', 'Rejected']];

function messagingPage() {
  const all = servers().filter(isAlive);
  const add = name => sum(all.map(server => server.metrics[name] ?? 0));
  const lost = add('messaging.dead-lettered') + add('messaging.dropped') + add('messaging.publish-failed');
  return [head('Messaging', periodPicker()),
    h('section', { class: 'panel' }, lost
      ? h('ul', { class: 'problems' }, h('li', { class: 'warning' }, icon('s-warning'), h('span', null, `${count(lost)} messages were not delivered since the servers were started. The table shows where. Messages that were given up are kept in Redis.`)))
      : badge('good', 'No lost message was recorded since the servers were started')),
    chartPanel('Messages per second', history(), { legend: ['Sent', 'Handled'], format: rate, height: 230, series: data => [
      { name: 'Sent', points: total(data, 5, Object.keys(data.servers)) }, { name: 'Handled', points: total(data, 6, Object.keys(data.servers)) }] }),
    h('section', { class: 'panel flush' }, h('h2', null, 'Since the start of each server'), content(use('overview', 5_000), () => h('div', { class: 'scroll', tabindex: 0 }, h('table', null,
      h('thead', null, h('tr', null, h('th', null, 'Server'), COUNTERS.map(([, label]) => h('th', { class: 'num' }, label)))),
      h('tbody', null, all.map(server => h('tr', { 'data-key': server.id }, h('td', null, serverLink(server.id)),
        COUNTERS.map(([name]) => h('td', { class: 'num' }, count(server.metrics[name] ?? 0)))))))))),
    h('section', { class: 'panel' }, h('h2', null, 'What the columns mean'), h('p', { class: 'muted' },
      'Given up: a durable message failed too often and was moved to the dead-letter stream. Dropped: a fast channel overflowed because a handler was too slow. Rejected: the signature, the age or the content of a message was not valid.'))];
}

const COMPONENT = { redis: 'Redis', database: 'Database', registry: 'Server registry' };
const FACTS = {
  product: ['Product', String], version: ['Version', String], uptimeSeconds: ['Running for', value => duration(Number(value))], memoryBytes: ['Memory used', value => bytes(Number(value))],
  memoryLimitBytes: ['Memory limit', value => (Number(value) ? bytes(Number(value)) : 'none')], clients: ['Connections', value => count(Number(value))],
  commandsPerSecond: ['Commands per second', value => count(Number(value))], persistence: ['Append-only file', value => (value === '1' ? 'on' : 'off')],
};

function healthPage() {
  const chart = history();
  const latency = column => data => [{ name: 'Latency', points: data.health.map(point => [point[0], point[column]]) }];
  return [head('Health', periodPicker()), content(use('health', 10_000), health => (!health.components.length ? h('div', { class: 'panel' }, noServers()) : [
    h('div', { class: 'columns' }, ['redis', 'database'].map(name => {
      const component = health.components.find(candidate => candidate.name === name) ?? { healthy: false, detail: 'Not reported', facts: {} };
      return h('section', { class: 'panel', 'data-key': name }, h('div', { class: 'head' }, h('h2', null, COMPONENT[name]), component.healthy ? badge('good', `Answers in ${milliseconds(component.latencyMs)}`) : badge('critical', component.detail)),
        Object.keys(component.facts).length ? facts(Object.entries(FACTS).filter(([key]) => key in component.facts).map(([key, [label, format]]) => [label, format(component.facts[key])]), true)
          : component.healthy && !isOwner() && h('p', { class: 'muted' }, 'The account of this service may not read further details.'));
    })),
    h('div', { class: 'columns' }, chartPanel('Redis latency', chart, { series: latency(1), format: milliseconds }), chartPanel('Database latency', chart, { series: latency(2), format: milliseconds })),
    h('section', { class: 'panel' }, h('div', { class: 'head' }, h('h2', null, COMPONENT.registry), health.components.filter(component => component.name === 'registry').map(component => badge(component.healthy ? 'good' : 'critical', component.detail)))),
  ]))];
}

const KINDS = { SERVER_STATUS: 'Server status', PLAYER_CONNECTED: 'Player joined', PLAYER_SWITCHED: 'Player changed server', PLAYER_DISCONNECTED: 'Player left', MAINTENANCE_ON: 'Maintenance started', MAINTENANCE_OFF: 'Maintenance ended', LOGIN: 'Dashboard login' };
/** Positions behind the first page of events that the user has opened, for one combination of filters. */
let older = { filter: '', positions: [] };

function eventsPage() {
  const { query } = route();
  const kind = query.get('kind') ?? '';
  const server = query.get('server') ?? '';
  const filter = new URLSearchParams([...(kind ? [['kind', kind]] : []), ...(server ? [['server', server]] : [])]).toString();
  if (older.filter !== filter) older = { filter, positions: [] };
  const path = `events?limit=50${filter && `&${filter}`}`;
  // The first page stands still while older pages are open. Otherwise events would move between the pages.
  const pages = [use(path, older.positions.length ? Infinity : 10_000), ...older.positions.map(position => use(`${path}&before=${position}`, Infinity))];
  const select = (name, value, options, all) => h('select', { name, onchange: event => {
    const next = new URLSearchParams(filter);
    event.target.value ? next.set(name, event.target.value) : next.delete(name);
    location.hash = `#/events?${next}`;
  } }, h('option', { value: '', selected: !value }, all), options.map(([id, label]) => h('option', { value: id, selected: id === value }, label)));
  const next = pages.at(-1).value?.next;
  return [head('Events'), h('div', { class: 'filters' }, !isOwner() && h('label', null, 'Kind', select('kind', kind, Object.entries(KINDS), 'All kinds')),
    h('label', null, 'Server', select('server', server, servers().map(({ id }) => [id, id]), 'All servers')), filter && h('a', { href: '#/events' }, 'Remove filters')),
  h('section', { class: 'panel flush' }, content(pages[0], () => {
    const events = pages.flatMap(page => page.value?.events ?? []);
    if (!events.length) return filter ? h('p', { class: 'empty' }, h('strong', null, 'No event matches the filters'), h('a', { href: '#/events' }, 'Remove filters')) : noEvents();
    return h('div', null, eventTable(events), next ? h('div', { class: 'more' }, h('button', { onclick: () => { older.positions.push(next); draw(); refresh(); } }, 'Show older events'))
      : pages.at(-1).loading && h('div', { class: 'more muted' }, 'Loading…'));
  }))];
}

// ---- networks of other people

/** Sends a change and shows its result. Returns whether it worked. */
async function change(path, method, body, done) {
  try {
    await api(path, { method, ...(body && { body: JSON.stringify(body) }) });
    toast(done);
    return true;
  } catch (error) {
    if (error.status === 401) showLogin('Your session has ended. Log in again.');
    else toast(`${error.message.replace(/\.$/, '')}.`);
    return false;
  }
}

function selectNetwork(id) {
  network = id;
  const networks = cache.get('networks');
  cache = new Map(networks ? [['networks', networks]] : []);
  draw();
  refresh();
}

async function deleteAccount({ name }) {
  if (!confirm(`Delete the account “${name}” with all its networks and their history? This cannot be undone.`)) return;
  if (!await change(`hosted/accounts/${name}`, 'DELETE', null, `The account ${name} was deleted.`)) return;
  cache.delete('hosted');
  draw();
  refresh();
}

async function removeNetwork({ id, name, account }, path) {
  if (!confirm(`Remove the network “${name}”${account === session.username ? '' : ` of ${account}`}? Its history on this dashboard is deleted and cannot be restored. The servers themselves are not changed.`)) return;
  if (!await change(`${path}/${id}`, 'DELETE', null, `The network ${name} was removed.`)) return;
  cache.delete(path);
  if (id === network) network = null;
  selectNetwork(network);
}

function networkTable(networks, path, removable) {
  return h('table', null, h('thead', null, h('tr', null, h('th', null, 'Network'), path === 'hosted' && h('th', null, 'Account'), h('th', { class: 'num' }, 'Servers'), h('th', null, 'Last report'), h('th'))),
    h('tbody', null, networks.map(item => h('tr', { 'data-key': item.id }, h('td', null, item.name), path === 'hosted' && h('td', null, item.account), h('td', { class: 'num' }, count(item.servers)),
      h('td', null, item.reportedAt ? when(item.reportedAt) : 'none yet'), h('td', { class: 'action' }, removable && h('button', { 'aria-label': `Remove: ${item.name}`, onclick: () => removeNetwork(item, path) }, 'Remove'))))));
}

function linkPage() {
  const code = linkCode();
  if (!isOwner()) return [head('Connect a network'), h('div', { class: 'panel' }, h('p', { class: 'empty' }, h('strong', null, 'This account belongs to this installation'), 'Log out, then open the address from the console again to create an account for the network.'))];
  return [head('Connect a network'), h('section', { class: 'panel' }, h('p', null, `The network whose console shows the code ${code} will appear in your account. Only continue if you have just run the command yourself.`),
    h('button', { class: 'primary', onclick: async () => {
      if (!await change('networks/claim', 'POST', { code }, 'The network is connected. Its servers appear within seconds.')) return;
      cache.delete('networks');
      location.hash = '#/account';
    } }, `Connect to ${session.username}`))];
}

function accountPage() {
  const submit = action => async event => {
    event.preventDefault();
    const form = event.target;
    await action(Object.fromEntries(new FormData(form)), form);
  };
  const password = (label, name, autocomplete) => h('label', null, label, h('input', { name, type: 'password', autocomplete, required: true, minlength: name === 'newPassword' && 12 }));
  return [head('Account'),
    h('section', { class: 'panel flush' }, h('h2', null, 'Your networks'), content(use('networks', 10_000), ({ networks }) => (networks.length ? networkTable(networks, 'networks', true) : h('p', { class: 'empty' }, 'No network is connected.')))),
    h('section', { class: 'panel' }, h('h2', null, 'Connect a network'), linkHelp('')),
    h('div', { class: 'columns' },
      h('section', { class: 'panel' }, h('h2', null, 'Change the password'), h('form', { class: 'form', onsubmit: submit(async (body, form) => {
        if (await change('account', 'PUT', body, 'The password was changed. Other devices were logged out.')) form.reset();
      }) }, password('Current password', 'password', 'current-password'), password('New password, at least 12 characters', 'newPassword', 'new-password'), h('button', { class: 'primary' }, 'Change password'))),
      h('section', { class: 'panel' }, h('h2', null, 'Delete the account'), h('p', { class: 'muted' }, 'Deletes the account, its networks and their history at once. This cannot be undone.'), h('form', { class: 'form', onsubmit: submit(async body => {
        if (!confirm('Delete your account with all networks and their history? This cannot be undone.')) return;
        if (await change('account', 'DELETE', body, 'The account was deleted.')) showLogin('The account was deleted.');
      }) }, password('Current password', 'password', 'current-password'), h('button', null, 'Delete account'))))];
}

function hostedPage() {
  return [head('Linked networks'), h('section', { class: 'panel flush' }, content(use('hosted', 10_000), ({ networks }) => (networks.length ? networkTable(networks, 'hosted', session.role === 'OPERATOR')
    : h('p', { class: 'empty' }, h('strong', null, 'Nobody has linked a network yet'), 'Other people connect theirs with this command in the console of their server:', linkCommand())))),
    h('section', { class: 'panel flush' }, h('h2', null, 'Accounts'), content(use('hosted', 10_000), ({ accounts }) => (accounts.length ? h('table', null,
      h('thead', null, h('tr', null, h('th', null, 'Account'), h('th', null, 'Created'), h('th'))),
      h('tbody', null, accounts.map(item => h('tr', { 'data-key': item.name }, h('td', null, item.name), h('td', null, when(item.createdAt)),
        h('td', { class: 'action' }, session.role === 'OPERATOR' && h('button', { 'aria-label': `Delete the account ${item.name}`, onclick: () => deleteAccount(item) }, 'Delete')))))) : h('p', { class: 'empty' }, 'There are no accounts.'))))];
}

function drawNetworks() {
  const networks = isOwner() ? use('networks', 10_000).value?.networks ?? [] : [];
  const select = $('#networks');
  select.hidden = networks.length < 2;
  const selected = networks.some(item => item.id === network) ? network : networks[0]?.id;
  morphChildren(select, h('div', null, networks.map(item => h('option', { value: item.id }, item.name))));
  if (selected && select.value !== selected) select.value = selected;
}

const PAGES = [['/', 'Overview', 'overview', overviewPage], ['/servers', 'Servers', 'servers', serversPage], ['/players', 'Players', 'players', playersPage],
  ['/messaging', 'Messaging', 'messaging', messagingPage], ['/health', 'Health', 'health', healthPage], ['/events', 'Events', 'events', eventsPage]];
const ACCOUNT = ['/account', 'Account', 'account', accountPage];
const HOSTED = ['/hosted', 'Linked networks', 'account', hostedPage];
/** Names of players never reach this dashboard from hosted networks. */
const pages = () => (isOwner() ? [...PAGES.filter(([path]) => path !== '/players'), ACCOUNT] : registration ? [...PAGES, HOSTED] : PAGES);

function route() {
  const [path, query] = (location.hash.slice(1) || '/').split('?');
  return { path, query: new URLSearchParams(query) };
}

function navigation(path) {
  const serverList = servers().filter(server => server.platform !== 'STANDALONE');
  return pages().map(([target, label, name]) => [
    h('a', { href: `#${target}`, 'data-key': target, 'aria-current': target === path && 'page' }, icon(`i-${name}`), label),
    // Long lists would push the other pages out of sight.
    name === 'servers' && serverList.length <= 12 && serverList.map(server => {
      const href = `/servers/${encodeURIComponent(server.id)}`;
      const [kind, text] = STATUS[server.status];
      return h('a', { class: 'sub', href: `#${href}`, 'data-key': href, 'aria-current': href === path && 'page', title: `${server.id}: ${text}` }, badge(kind, h('span', null, server.id)));
    }),
  ]);
}

// ---- frame

function draw() {
  const { path } = route();
  needs = new Map();
  const serverId = path.startsWith('/servers/') && decodeURIComponent(path.slice('/servers/'.length));
  const page = linkCode() ? ['/link', 'Connect a network', '', linkPage] : pages().find(([target]) => target === path);
  const view = h('div', null, serverId ? serverPage(serverId) : page ? page[3]() : [head('Page not found'), h('a', { href: '#/' }, 'Go to the overview')]);
  morphChildren($('#view'), view);
  morphChildren($('#nav'), h('div', null, navigation(path)));
  document.title = `${serverId || page?.[1] || 'Page not found'} – ServerCore`;
  drawNetworks();
  $('#network').textContent = cache.get('overview')?.value?.network ?? '';
  const connection = unreachableSince ? `No connection to the administration service since ${timeOfDay.format(unreachableSince)}. The page shows the last known state and keeps trying.` : '';
  if ($('#connection').textContent !== connection) $('#connection').textContent = connection;
  drawGraphics();
}

function drawGraphics() {
  document.querySelectorAll('.chart').forEach(element => drawChart(element, element.chart));
  document.querySelectorAll('.topology').forEach(drawLines);
}

/** Connects every proxy with every game server. */
function drawLines(topology) {
  let svg = topology.querySelector('.lines');
  if (!svg) {
    svg = document.createElementNS(SVG, 'svg');
    svg.setAttribute('class', 'lines');
    svg.setAttribute('aria-hidden', 'true');
    topology.prepend(svg);
  }
  const box = topology.getBoundingClientRect();
  const paths = [];
  const backends = topology.querySelectorAll('.backends .node');
  for (const proxy of topology.querySelectorAll('.proxies .node')) {
    const start = proxy.getBoundingClientRect();
    for (const backend of backends) {
      const end = backend.getBoundingClientRect();
      const [x1, y1, x2, y2] = [start.left + start.width / 2 - box.left, start.bottom - box.top, end.left + end.width / 2 - box.left, end.top - box.top];
      // Lines to further rows run behind the cards of the first row.
      paths.push([`M${x1},${y1}C${x1},${y1 + 34} ${x2},${y2 - 34} ${x2},${y2}`, proxy.dataset.live && backend.dataset.live]);
    }
  }
  while (svg.childElementCount > paths.length) svg.lastChild.remove();
  while (svg.childElementCount < paths.length) svg.append(document.createElementNS(SVG, 'path'));
  paths.forEach(([line, live], index) => {
    const path = svg.children[index];
    if (path.getAttribute('d') !== line) path.setAttribute('d', line);
    path.setAttribute('class', live ? 'live' : '');
  });
}

/** Turns the login into the form for a new account and back. */
function setRegistering(registering) {
  $('#login-form').dataset.registering = registering ? 'yes' : '';
  $('#login-title').textContent = registering ? 'Create your account' : 'Log in to ServerCore';
  $('#login-intro').textContent = linkCode() ? `${registering ? 'It' : 'Your account'} will be connected to the network whose console shows ${linkCode()}.`
    : registration ? `Do you run a network? Type “servercore link ${location.origin}” into the console of your server to get an account.` : '';
  $('#login-hint').hidden = $('#login-terms').hidden = !registering;
  $('#login-legal').hidden = registering || !registration;
  $('#login-submit').textContent = registering ? 'Create account' : 'Log in';
  $('#login-switch').hidden = !linkCode();
  $('#login-switch').textContent = registering ? 'I already have an account' : 'Create a new account';
  $('#password').autocomplete = registering ? 'new-password' : 'current-password';
}
const isRegistering = () => $('#login-form').dataset.registering === 'yes';
$('#login-switch').onclick = () => {
  setRegistering(!isRegistering());
  $('#login-message').textContent = '';
  $('#username').focus();
};

function showLogin(message = '') {
  session = null;
  network = null;
  setRegistering(registration && Boolean(linkCode()));
  cache = new Map();
  needs = new Map();
  $('#view').replaceChildren();
  $('#app').hidden = true;
  $('#login').hidden = false;
  $('#login-message').textContent = message;
  $('#password').value = '';
  document.title = `${isRegistering() ? 'Create an account' : 'Log in'} – ServerCore`;
  ($('#username').value ? $('#password') : $('#username')).focus();
}

function showApp(user) {
  session = user;
  $('#login').hidden = true;
  $('#app').hidden = false;
  $('#user').textContent = user.username;
  $('#role').textContent = { OPERATOR: 'Operator', VIEWER: 'Viewer', OWNER: 'Owner' }[user.role];
  draw();
  refresh();
}

$('#login-form').onsubmit = async event => {
  event.preventDefault();
  const button = event.target.querySelector('button');
  button.disabled = true;
  $('#login-message').textContent = '';
  try {
    const registering = isRegistering();
    const user = await api(registering ? 'register' : 'login', { method: 'POST', body: JSON.stringify({ username: $('#username').value.trim(), password: $('#password').value, ...(registering && { code: linkCode() }) }) });
    if (registering) window.history.replaceState(null, '', '#/');
    showApp(user);
    $('#password').value = '';
    $('#content').focus({ preventScroll: true });
  } catch (error) {
    $('#login-message').textContent = `${error.message.replace(/\.$/, '')}.`;
    $('#password').select();
  } finally {
    button.disabled = false;
  }
};

$('#logout').onclick = async () => {
  try {
    await api('logout', { method: 'POST' });
    showLogin();
  } catch (error) {
    if (error.status === 401) showLogin();
    else toast(`You are still logged in. ${error.message}.`);
  }
};

function setTheme(theme) {
  document.documentElement.dataset.theme = theme;
}
setTheme(localStorage.getItem('theme') === 'light' ? 'light' : 'dark');
$('#theme').onclick = () => {
  setTheme(document.documentElement.dataset.theme === 'light' ? 'dark' : 'light');
  localStorage.setItem('theme', document.documentElement.dataset.theme); // Only after a choice, as the privacy policy says.
};

$('#networks').onchange = event => selectNetwork(event.target.value);

addEventListener('hashchange', () => {
  if (!session) {
    setRegistering(registration && Boolean(linkCode()));
    return;
  }
  if ($('#sidebar').matches(':popover-open')) $('#sidebar').hidePopover();
  const samePage = document.title;
  draw();
  if (document.title !== samePage) {
    scrollTo(0, 0);
    $('#content').focus({ preventScroll: true });
  }
  refresh();
});
document.addEventListener('visibilitychange', refresh);
new ResizeObserver(drawGraphics).observe($('#view'));
setInterval(refresh, 1_000);

try {
  registration = (await api('registration')).open;
  $('#legal').hidden = !registration;
  showApp(await api('session'));
} catch (error) {
  showLogin(error.status === 401 ? '' : `${error.message}.`);
}
