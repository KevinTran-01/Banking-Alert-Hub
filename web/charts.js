// Counts and traces are computed from the same records used by the tables.
window.Charts = (function () {
  'use strict';
  const colors = { telemetry: '#43dfbd', system: '#9681ff', error: '#ff727e' };
  const kinds = { telemetry: 'Telemetry', system: 'System logs', error: 'Error logs' };
  const label = ms => new Date(ms).toISOString().slice(11, 16);
  const fmt = number => number.toLocaleString('en-US');
  const hidden = new Set();
  let cached;

  function histogram(events, start, duration, bins) {
    const data = Array(bins).fill(0);
    for (const e of events) {
      const index = Math.floor((Date.parse(e.timestamp) - start) / duration * bins);
      data[Math.min(index, bins - 1)]++;
    }
    return data;
  }

  function line(values, max, width, height) {
    const step = width / (values.length - 1);
    const y = n => +(height * (1 - n / max)).toFixed(2);
    let path = `M0 ${y(values[0])}`;
    for (let i = 1; i < values.length; i++) {
      const x = +((i - 0.5) * step).toFixed(2);
      path += ` C${x} ${y(values[i - 1])} ${x} ${y(values[i])} ${(i * step).toFixed(2)} ${y(values[i])}`;
    }
    return path;
  }

  function trace(id, values, max, w, h, color, opacity, stroke) {
    const d = line(values, max, w, h);
    return `<defs><linearGradient id="${id}" x2="0" y2="1">
      <stop stop-color="${color}" stop-opacity="${opacity}"/>
      <stop offset="1" stop-color="${color}" stop-opacity="0.01"/>
    </linearGradient></defs>
    <path fill="url(#${id})" d="${d} V${h} H0 Z"/>
    <path fill="none" stroke="${color}" stroke-width="${stroke}" vector-effect="non-scaling-stroke" d="${d}"/>`;
  }

  function metrics(events, situations, start, duration) {
    const alerts = events.filter(e => e.situationId);
    const active = situations.filter(s => s.status !== 'resolved');
    const counts = (rows) => histogram(rows, start, duration, 32);
    const history = rows => Array.from({ length: 32 }, (_, i) => {
      const t = start + duration * (i + 1) / 32;
      return rows.filter(s => Date.parse(s.firstSeen) <= t && (!s.resolvedAt || Date.parse(s.resolvedAt) > t)).length;
    });
    const critical = s => s.severity === 'critical';
    const cards = [
      ['pulse', 'Events ingested', events.length, counts(events), colors.telemetry, 'events'],
      ['bell', 'Alerts triggered', alerts.length, counts(alerts), '#aa91ff', 'alerts'],
      ['layers', 'Active situations', active.length, history(situations), '#ffb35b', 'active'],
      ['critical', 'Critical situations', active.filter(critical).length, history(situations.filter(critical)), colors.error, 'critical']
    ];
    return cards.map(([glyph, name, value, trend, color, target]) =>
      `<button data-metric="${target}" class="metric card" style="--accent:${color}">
        <span class="metric-name">${icon(glyph, 18)}${name}</span>
        <span class="metric-bottom"><strong>${fmt(value)}</strong>
          <svg aria-hidden="true" viewBox="0 -4 110 42" preserveAspectRatio="none">
            ${trace('spark-' + target, trend, Math.max(1, ...trend), 110, 35, color, 0.23, 1.8)}
          </svg>
        </span>
      </button>`).join('');
  }

  function volume(events, start, duration) {
    const bins = duration === 3600000 ? 120 : duration === 1800000 ? 90 : 60;
    const keys = Object.keys(kinds);
    const series = keys.map(key => histogram(events.filter(e => e.kind === key), start, duration, bins));
    const cap = Math.max(4, ...series.flat());
    const unit = cap <= 16 ? 1 : cap <= 40 ? 2 : 5;
    const top = Math.ceil(cap / (4 * unit)) * (4 * unit);
    cached = { series, start, bins, duration, top };
    const labels = keys.map(key => `<button data-legend="${key}" aria-pressed="${!hidden.has(key)}">
      <i style="--dot:${colors[key]}"></i>${kinds[key]}</button>`).join('');
    const curves = series.map((ys, i) => hidden.has(keys[i]) ? '' :
      trace('line-' + i, ys, top, 900, 175, colors[keys[i]], i ? 0.14 : 0.23, 2)).join('');
    return `<div class="volume-head"><h2>Event volume</h2><div class="legend">${labels}</div></div>
      <div class="plot" role="img" aria-label="Events per ${duration / bins / 1000} seconds, by source type">
        ${[0, 1, 2, 3, 4].map(i => `<div class="grid-line" style="top:${i * 25}%"><span>${top - i * top / 4}</span></div>`).join('')}
        <svg class="traces" preserveAspectRatio="none" viewBox="0 0 900 175">${curves}</svg>
        <div class="x-axis">${[0,1,2,3,4,5,6].map(i => `<span>${i < 6 ? label(start + duration * i / 6) : 'Now'}</span>`).join('')}</div>
        <div class="cursor" hidden></div><div class="chart-tip" hidden></div>
      </div>`;
  }

  function point(plot, clientX) {
    const { series, bins, start, duration, top } = cached;
    const rect = plot.getBoundingClientRect();
    const i = Math.max(0, Math.min(bins - 1, Math.round((clientX - rect.left) / rect.width * (bins - 1))));
    const position = i / (bins - 1);
    const marker = plot.querySelector('.cursor');
    const tip = plot.querySelector('.chart-tip');
    marker.hidden = tip.hidden = false;
    marker.style.left = position * 100 + '%';
    tip.style.left = `clamp(0px, calc(${position * 100}% ${position > 0.5 ? '- 164px' : '+ 12px'}), 100% - 152px)`;
    const keys = Object.keys(kinds);
    marker.innerHTML = keys.map((key, j) => hidden.has(key) ? '' :
      `<i style="--dot:${colors[key]};top:${100 - 100 * series[j][i] / top}%"></i>`).join('');
    const date = new Date(start + duration * i / bins);
    tip.innerHTML = `<b>${date.toISOString().slice(11, 19)} UTC</b>` +
      keys.map((key, j) => hidden.has(key) ? '' :
        `<span><i style="--dot:${colors[key]}"></i>${kinds[key]}<strong>${series[j][i]}</strong></span>`).join('');
  }

  function toggle(key) {
    if (hidden.has(key)) hidden.delete(key);
    else if (hidden.size < 2) hidden.add(key);
    else hidden.clear();
  }

  return { metrics, volume, toggle, point, kinds };
})();
