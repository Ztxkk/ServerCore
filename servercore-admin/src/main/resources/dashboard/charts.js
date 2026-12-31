// Line charts with a crosshair, a tooltip and the same numbers as a table.

const SVG = 'http://www.w3.org/2000/svg';
const MINUTE = 60_000, HOUR = 60 * MINUTE, DAY = 24 * HOUR;
const TIME_STEPS = [5 * MINUTE, 10 * MINUTE, 15 * MINUTE, 30 * MINUTE, HOUR, 2 * HOUR, 3 * HOUR, 6 * HOUR, 12 * HOUR, DAY, 2 * DAY, 5 * DAY, 10 * DAY];
const LEFT = 46, RIGHT = 14, TOP = 10, BOTTOM = 24;

const clock = new Intl.DateTimeFormat('en-GB', { hour: '2-digit', minute: '2-digit' });
const day = new Intl.DateTimeFormat('en-GB', { day: 'numeric', month: 'short' });
const full = new Intl.DateTimeFormat('en-GB', { day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit' });

function svg(tag, attributes, parent) {
  const element = document.createElementNS(SVG, tag);
  for (const [name, value] of Object.entries(attributes)) element.setAttribute(name, value);
  parent?.append(element);
  return element;
}

function html(tag, className, text) {
  const element = document.createElement(tag);
  element.className = className;
  if (text !== undefined) element.textContent = text;
  return element;
}

/** Rounds up to a number that divides into clean ticks. */
function niceMax(value) {
  if (value <= 4) return 4;
  const size = 10 ** Math.floor(Math.log10(value));
  return [1, 2, 4, 5, 8, 10].map(factor => factor * size).find(candidate => candidate >= value);
}

function timeTicks(from, to, width) {
  const step = TIME_STEPS.find(candidate => (to - from) / candidate <= width / 75) ?? TIME_STEPS.at(-1);
  // Aligned to the local day, so that ticks sit on full hours.
  const offset = new Date(from).getTimezoneOffset() * MINUTE;
  const ticks = [];
  for (let at = Math.ceil((from - offset) / step) * step + offset; at <= to; at += step) ticks.push(at);
  return { ticks, format: step >= DAY ? day : clock };
}

/**
 * Draws into an element. Does nothing if neither the data nor the width has changed.
 *
 * spec: { label, data: { from, to, step }, series: [{ name, points: [[time, value|null], ...] }], max?, format(value) }
 */
export function drawChart(host, spec) {
  const width = Math.round(host.clientWidth);
  if (!width || host.drawn?.width === width && host.drawn.data === spec.data && host.drawn.label === spec.label) return;
  if (host.matches(':hover') && host.drawn?.width === width && host.drawn.label === spec.label) return; // Do not disturb the reader.
  host.drawn = { width, data: spec.data, label: spec.label };
  const wasOpen = host.querySelector('details')?.open;
  host.replaceChildren();

  const { from, to, step } = spec.data;
  const height = spec.height ?? 180;
  const values = spec.series.flatMap(series => series.points.map(point => point[1])).filter(value => value !== null);
  if (!values.length) {
    host.append(html('p', 'empty', 'No samples in this period yet. The first ones appear about a minute after the service has started.'));
    return;
  }
  const highest = Math.max(...values);
  const max = spec.max ?? niceMax(highest);
  const x = at => LEFT + (at - from) / (to - from) * (width - LEFT - RIGHT);
  const y = value => TOP + (1 - Math.min(value, max) / max) * (height - TOP - BOTTOM);

  const last = spec.series.map(series => `${series.name} ${spec.format(series.points.findLast(point => point[1] !== null)?.[1] ?? 0)}`);
  const root = svg('svg', { viewBox: `0 0 ${width} ${height}`, role: 'img', tabindex: 0,
    'aria-label': `${spec.label}. Latest: ${last.join(', ')}. Highest: ${spec.format(highest)}. Use the arrow keys to read single values.` }, host);
  for (let i = 0; i <= 4; i += height < 150 ? 2 : 1) {
    const value = max * i / 4;
    svg('line', { class: i ? 'grid' : 'axis', x1: LEFT, x2: width - RIGHT, y1: y(value), y2: y(value) }, root);
    svg('text', { x: LEFT - 8, y: y(value) + 4, 'text-anchor': 'end' }, root).textContent = spec.format(value);
  }
  const { ticks, format } = timeTicks(from, to, width - LEFT - RIGHT);
  for (const at of ticks) {
    svg('text', { x: x(at), y: height - 5, 'text-anchor': x(at) > width - 24 ? 'end' : 'middle' }, root).textContent = format.format(at);
  }
  spec.series.forEach((series, index) => {
    const color = `series-${index + 1}`;
    for (const run of runs(series.points, step)) {
      const line = run.map(point => `${x(point[0]).toFixed(1)},${y(point[1]).toFixed(1)}`).join('L');
      if (spec.series.length === 1) svg('path', { class: `area ${color}`, d: `M${x(run[0][0]).toFixed(1)},${y(0)}L${line}L${x(run.at(-1)[0]).toFixed(1)},${y(0)}Z` }, root);
      // A single sample has no length. The round cap makes it visible as a dot.
      svg('path', { class: `line ${color}`, d: `M${line}${run.length === 1 ? 'h.01' : ''}` }, root);
    }
  });

  // crosshair
  const times = [...new Set(spec.series.flatMap(series => series.points.map(point => point[0])))].sort((a, b) => a - b);
  const lookup = spec.series.map(series => new Map(series.points));
  const marker = svg('g', { visibility: 'hidden' }, root);
  const cross = svg('line', { class: 'cross', y1: TOP, y2: height - BOTTOM }, marker);
  const dots = spec.series.map((series, index) => svg('circle', { class: `dot series-${index + 1}`, r: 5 }, marker));
  const tip = html('div', 'tip');
  tip.hidden = true;
  host.append(tip);
  let current = times.length - 1;
  const show = index => {
    current = Math.max(0, Math.min(times.length - 1, index));
    const at = times[current];
    cross.setAttribute('x1', x(at));
    cross.setAttribute('x2', x(at));
    tip.replaceChildren(html('small', '', full.format(at)));
    spec.series.forEach((series, i) => {
      const value = lookup[i].get(at) ?? null;
      dots[i].setAttribute('visibility', value === null ? 'hidden' : 'inherit');
      if (value !== null) {
        dots[i].setAttribute('cx', x(at));
        dots[i].setAttribute('cy', y(value));
      }
      const row = html('div', '');
      row.append(html('span', `key series-${i + 1}`), html('strong', '', value === null ? 'no value' : spec.format(value)), html('span', 'muted', series.name));
      tip.append(row);
    });
    marker.setAttribute('visibility', 'visible');
    tip.hidden = false;
    const left = x(at) + 12;
    tip.style.left = `${left + tip.offsetWidth > width ? Math.max(0, x(at) - 12 - tip.offsetWidth) : left}px`;
  };
  const hide = () => {
    marker.setAttribute('visibility', 'hidden');
    tip.hidden = true;
  };
  root.addEventListener('pointermove', event => {
    const at = from + (event.clientX - root.getBoundingClientRect().left - LEFT) / (width - LEFT - RIGHT) * (to - from);
    show(times.reduce((best, time, index) => Math.abs(time - at) < Math.abs(times[best] - at) ? index : best, 0));
  });
  root.addEventListener('pointerleave', hide);
  root.addEventListener('blur', hide);
  root.addEventListener('focus', () => { if (root.matches(':focus-visible')) show(times.length - 1); });
  root.addEventListener('keydown', event => {
    const target = { ArrowLeft: current - 1, ArrowRight: current + 1, Home: 0, End: times.length - 1 }[event.key];
    if (target !== undefined) {
      event.preventDefault();
      show(target);
    }
  });

  // table
  const details = html('details', 'data');
  details.append(html('summary', '', 'Show as a table'));
  details.addEventListener('toggle', () => {
    if (!details.open || details.childElementCount > 1) return;
    const scroll = html('div', 'scroll');
    scroll.tabIndex = 0;
    const table = html('table', '');
    const headRow = table.createTHead().insertRow();
    ['Time', ...spec.series.map(series => series.name)].forEach((text, i) => headRow.append(html('th', i ? 'num' : '', text)));
    const body = table.createTBody();
    for (const at of times.toReversed()) {
      const row = body.insertRow();
      row.append(html('td', '', full.format(at)));
      lookup.forEach(map => row.append(html('td', 'num', (map.get(at) ?? null) === null ? '–' : spec.format(map.get(at)))));
    }
    scroll.append(table);
    details.append(scroll);
  });
  details.open = !!wasOpen;
  host.append(details);
}

/** Splits a line where samples are missing, because nothing is known about the time in between. */
function runs(points, step) {
  const result = [];
  let previous = null;
  for (const point of points) {
    if (point[1] === null) {
      previous = null;
      continue;
    }
    if (previous === null || point[0] - previous > step * 2.5) result.push([]);
    result.at(-1).push(point);
    previous = point[0];
  }
  return result;
}
