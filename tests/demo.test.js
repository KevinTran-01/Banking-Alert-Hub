'use strict';

const { test } = require('node:test');
const assert = require('node:assert/strict');
const { createDemo } = require('../web/demo.js');

const start = Date.parse('2026-01-01T12:00:00Z');

test('the seeded hour replays deterministically and each alert belongs to one situation', () => {
  const { engine } = createDemo(start);
  const events = engine.recent();
  assert.deepEqual(events, createDemo(start).engine.recent());
  assert.deepEqual([...new Set(events.map(e => e.kind))].sort(), ['error', 'system', 'telemetry']);
  assert.equal(new Set(events.map(e => e.bank)).size, 5);
  const { active, critical, resolved, alerts } = engine.stats();
  assert.deepEqual({ active, critical, resolved }, { active: 8, critical: 2, resolved: 12 });
  assert.equal(events.filter(e => e.situationId).length, alerts);
  for (const row of engine.list()) {
    const matches = events.filter(e => e.situationId === row.id);
    assert.equal(matches.length, row.eventCount);
    assert.equal(matches[0].timestamp, row.lastSeen);
    assert.equal(matches.at(-1).timestamp, row.firstSeen);
  }
});

test('a burst groups, survives redelivery and acknowledgement, then opens a new ID after resolution', () => {
  const demo = createDemo(start);
  const burst = (count, seconds) => demo.simulate('harbor', 'auth-latency', 950, count, start + seconds * 1000);
  const { situationId } = burst(25, 0);
  const row = demo.engine.get(situationId);
  assert.equal(row.eventCount, 25);
  assert.equal(row.events.length, 20);
  assert.deepEqual(demo.engine.ingest(row.events[0]), { outcome: 'duplicate', situationId });
  demo.transition(situationId, 'acknowledge', start + 1000);
  assert.deepEqual(burst(2, 2), { outcome: 'grouped', situationId });
  assert.equal(demo.engine.get(situationId).status, 'acknowledged');
  const closed = demo.transition(situationId, 'resolve', start + 3000);
  assert.equal(closed.eventCount, 27);
  assert.equal(closed.resolvedAt, new Date(start + 3000).toISOString());
  const next = burst(1, 4);
  assert.equal(next.outcome, 'opened');
  assert.notEqual(next.situationId, situationId);
});

test('policy edits affect future simulated observations without rewriting history', () => {
  const { simulate, engine } = createDemo(start);
  const send = () => simulate('harbor', 'transfer-errors', 4, 1, start);
  assert.equal(send().outcome, 'filtered');
  engine.setPolicy('transfer-errors', { threshold: 4 });
  assert.equal(send().outcome, 'opened');
  engine.setPolicy('transfer-errors', { enabled: false });
  assert.equal(send().outcome, 'filtered');
  assert.deepEqual(engine.recent().slice(0, 3).map(e => e.outcome), ['filtered', 'opened', 'filtered']);
});

test('live ticks replace the full event buffer while preserving lifetime counters', () => {
  const { engine, tick } = createDemo(start);
  const before = engine.stats();
  for (let i = 1; i <= 2600; i++) tick(start + i * 2000);
  const recent = engine.recent();
  assert.equal(recent.length, 5000);
  assert.ok(Date.parse(recent.at(-1).timestamp) > start);
  assert.equal(engine.stats().events, before.events + 5200);
  assert.equal(engine.stats().duplicates, 0);
});
