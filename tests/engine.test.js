'use strict';

const { test } = require('node:test');
const assert = require('node:assert/strict');
const { createEngine, validateEvent, policies } = require('../web/engine.js');

const start = Date.parse('2026-01-01T10:00:00Z');
const at = seconds => new Date(start + seconds * 1000).toISOString();

function sample(eventId, offset = 0, extra = {}) {
  return {
    eventId, bank: 'meridian', service: 'card-auth', environment: 'production', region: 'us-east-1',
    kind: 'telemetry', policyId: 'auth-latency', value: 800, message: 'Card authorization p95',
    timestamp: at(offset), ...extra
  };
}

test('normalizes timestamps, drops unknown fields and rejects invalid input without recording it', () => {
  const input = sample('a', 0, { timestamp: '2026-01-01T05:00:00-05:00', extra: 123 });
  assert.deepEqual(validateEvent(input), sample('a'));
  const engine = createEngine();
  for (const invalid of [
    { value: NaN }, { value: Infinity }, { value: '900' }, { value: -1 }, { message: '  ' },
    { bank: 'unknown' }, { kind: 'error' }, { policyId: 'unknown' }, { service: null },
    { timestamp: '2026-01-01T00:00:00' }, { timestamp: '2026-02-30T00:00:00Z' }
  ]) {
    assert.throws(() => engine.ingest({ ...input, ...invalid }), TypeError);
  }
  assert.equal(engine.stats().events, 0);
  assert.equal(engine.ingest(input).outcome, 'opened');
});

test('all policies trigger at equality and filter below threshold', () => {
  const engine = createEngine();
  for (const { id, service, kind, threshold, severity } of policies) {
    const event = sample(id, 0, { policyId: id, service, kind, value: threshold });
    const below = { ...event, eventId: id + '-below', value: threshold - 0.1 };
    assert.deepEqual(engine.ingest(below), { outcome: 'filtered', situationId: null });
    const result = engine.ingest(event);
    assert.equal(result.outcome, 'opened');
    assert.equal(engine.get(result.situationId).severity, severity);
  }
  assert.equal(engine.stats().total, policies.length);
  assert.equal(engine.stats().filtered, policies.length);
});

test('deduplicates both filtered and triggering observations across local policy edits', () => {
  const engine = createEngine();
  const id = 'auth-latency';
  engine.setPolicy(id, { enabled: false });
  assert.equal(engine.ingest(sample('off')).outcome, 'filtered');
  engine.setPolicy(id, { enabled: true, threshold: 900 });
  assert.equal(engine.ingest(sample('below')).outcome, 'filtered');
  assert.equal(engine.ingest(sample('off')).outcome, 'duplicate');
  const input = sample('on', 0, { value: 900 });
  const { situationId } = engine.ingest(input);
  engine.setPolicy(id, { enabled: false });
  assert.deepEqual(engine.ingest(input), { outcome: 'duplicate', situationId });
  assert.equal(engine.get(situationId).eventCount, 1);
  assert.equal(engine.stats().duplicates, 2);
  assert.equal(engine.recent().length, 3);
  assert.throws(() => engine.setPolicy(id, { threshold: -1 }), TypeError);
  assert.equal(createEngine().ingest(sample('off')).outcome, 'opened');
});

test('slides the window on each matching alert but ignores filtered observations', () => {
  const engine = createEngine();
  const { situationId } = engine.ingest(sample('a'));
  assert.equal(engine.ingest(sample('b', 300)).situationId, situationId);
  assert.equal(engine.ingest(sample('c', 600)).situationId, situationId);
  engine.ingest(sample('normal', 700, { value: 300 }));
  assert.equal(engine.ingest(sample('d', 901)).outcome, 'opened');
  assert.equal(engine.get(situationId).eventCount, 3);
  assert.equal(engine.list()[0].lastSeen, at(901));
});

test('late events can move firstSeen back without losing newer observations or merging IDs', () => {
  const engine = createEngine();
  const a = engine.ingest(sample('a', 0));
  const b = engine.ingest(sample('b', 480));
  assert.equal(engine.ingest(sample('bridge', 240)).situationId, b.situationId);
  const updated = engine.get(b.situationId);
  assert.equal(updated.firstSeen, at(240));
  assert.equal(updated.lastSeen, at(480));
  assert.equal(engine.get(a.situationId).eventCount, 1);
});

test('keeps banks, services, environments, regions and policies separate', () => {
  const engine = createEngine();
  engine.ingest(sample('base'));
  for (const extra of [
    { bank: 'apex' }, { service: 'card-api' }, { environment: 'staging' },
    { region: 'eu-west-1' }, { policyId: 'network' }
  ]) {
    const event = sample(Object.keys(extra)[0], 10, extra);
    assert.equal(engine.ingest(event).outcome, 'opened');
  }
  assert.equal(engine.stats().total, 6);
});

test('keeps delivery and human actions separate, and never reopens a resolved situation', () => {
  let now = start + 120_000;
  const engine = createEngine({ clock: () => now });
  const { situationId } = engine.ingest(sample('a'));
  assert.equal(engine.stats().meanAcknowledgementSeconds, null);
  const ack = engine.transition(situationId, 'acknowledge');
  assert.equal(ack.status, 'acknowledged');
  assert.equal(ack.deliveryStatus, 'simulated');
  assert.equal(ack.acknowledgedAt, at(120));
  assert.equal(engine.ingest(sample('b', 130)).outcome, 'grouped');
  assert.equal(engine.get(situationId).status, 'acknowledged');
  assert.throws(() => engine.transition(situationId, 'acknowledge'));
  now = start + 180_000;
  engine.transition(situationId, 'resolve');
  assert.throws(() => engine.transition(situationId, 'acknowledge'));
  assert.throws(() => engine.transition(situationId, 'resolve'));
  const next = engine.ingest(sample('c', 181));
  assert.equal(next.outcome, 'opened');
  assert.notEqual(next.situationId, situationId);
  now += 61_000;
  engine.transition(next.situationId, 'resolve');
  assert.deepEqual(engine.stats(), {
    events: 3, alerts: 3, duplicates: 0, filtered: 0, total: 2, open: 0, acknowledged: 0,
    resolved: 2, active: 0, critical: 0, bySeverity: { critical: 2, high: 0, medium: 0 },
    meanAcknowledgementSeconds: 120, meanResolutionSeconds: 120
  });
});

test('bounds the event log, contributing samples, deduplication and retained situations', () => {
  const engine = createEngine({ maxEvents: 3, maxIds: 4, maxSituations: 2 });
  for (let i = 0; i < 25; i++) engine.ingest(sample(String(i), i));
  const [row] = engine.list();
  assert.equal(row.events.length, 20);
  assert.equal(row.eventCount, 25);
  assert.deepEqual(engine.recent().map(e => e.eventId), ['24', '23', '22']);
  assert.equal(engine.ingest(sample('0')).outcome, 'grouped');
  const closed = engine.ingest(sample('closed', 0, { bank: 'apex' }));
  engine.transition(closed.situationId, 'resolve');
  engine.ingest(sample('new', 0, { bank: 'crest' }));
  assert.equal(engine.get(closed.situationId), undefined);
  assert.equal(engine.list().length, 2);
  row.events.length = 0;
  assert.equal(engine.get(row.id).events.length, 20);
});
