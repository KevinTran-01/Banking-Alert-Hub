'use strict';

const test = require('node:test');
const assert = require('node:assert/strict');
const { once } = require('node:events');
const http = require('node:http');
const { setImmediate, setTimeout } = require('node:timers/promises');
const { createEngine } = require('../web/engine.js');
const { createRegistration } = require('../server/registration.js');
const { createServer } = require('../server/index.js');

const sample = {
  eventId: 'evt-demo-1', bank: 'meridian', service: 'card-auth',
  environment: 'production', region: 'us-east-1', kind: 'telemetry',
  policyId: 'auth-latency', value: 1840, message: 'Authorization latency above target',
  timestamp: '2026-01-01T10:00:00.000Z'
};

async function start(t, options) {
  const server = createServer(options);
  server.listen(0, '127.0.0.1');
  await once(server, 'listening');
  t.after(() => new Promise(resolve => server.close(resolve)));
  const base = 'http://127.0.0.1:' + server.address().port;
  const request = (path, init) => fetch(base + '/api/v1' + path, init);
  const get = async path => {
    const response = await request(path);
    assert.equal(response.status, 200);
    return response.json();
  };
  const post = (body, headers = {}) => request('/events', {
    method: 'POST', body: JSON.stringify(body), headers: { 'Content-Type': 'application/json', ...headers }
  });
  return { base, request, get, post };
}

test('validation follows handoff, and a full worker rejects new work without issuing a receipt', async t => {
  const registration = createRegistration(createEngine(), { capacity: 1 });
  t.after(registration.close);
  const reply = registration.submit({ ...sample, value: '1840' }, true);
  assert.equal(reply.status, 202);
  assert.equal(registration.receipt(sample.eventId).state, 'accepted');
  assert.equal(registration.submit({ ...sample, eventId: 'second' }).status, 503);
  assert.equal(registration.receipt('second'), undefined);
  await setImmediate();
  assert.equal(registration.receipt(sample.eventId).state, 'rejected');
  assert.equal(registration.receipt(sample.eventId).attempts, 0);
  assert.equal(registration.submit({ ...sample, eventId: 'second' }).status, 202);
});

test('a failed send retries with the original ID while duplicate submissions reuse the receipt', async t => {
  const engine = createEngine();
  const registration = createRegistration(engine, { retryMs: 20 });
  t.after(registration.close);
  registration.submit(sample, true);
  await setImmediate();
  assert.equal(registration.receipt(sample.eventId).state, 'retrying');
  assert.deepEqual(engine.recent(), []);
  assert.equal(registration.submit(sample).status, 200);
  await setTimeout(40);
  assert.equal(registration.receipt(sample.eventId).attempts, 2);
  assert.equal(registration.receipt(sample.eventId).state, 'processed');
  assert.deepEqual(engine.recent().map(event => event.eventId), [sample.eventId]);
});

test('consumer errors do not retry a successful publication', async t => {
  const registration = createRegistration({ ingest() { throw new Error('Consumer offline'); } });
  t.after(registration.close);
  registration.submit(sample);
  await setImmediate();
  assert.equal(registration.receipt(sample.eventId).state, 'failed');
  assert.equal(registration.receipt(sample.eventId).attempts, 1);
});

test('HTTP workflow groups related signals and synchronizes actions with the snapshot', async t => {
  const { get, post, request } = await start(t);
  const accepted = await post(sample);
  assert.equal(accepted.status, 202);
  assert.equal(accepted.headers.get('location'), '/api/v1/events/evt-demo-1');
  assert.equal((await accepted.json()).state, 'accepted');
  const receipt = await get('/events/evt-demo-1');
  assert.equal(receipt.outcome, 'opened');
  assert.equal((await post(sample)).status, 200);
  await post({ ...sample, eventId: 'evt-demo-2', timestamp: '2026-01-01T10:01:00.000Z' });
  assert.equal((await get('/events/evt-demo-2')).outcome, 'grouped');
  assert.equal((await get('/events')).length, 2);
  assert.equal((await get('/situations')).length, 1);

  const path = '/situations/' + receipt.situationId;
  assert.equal((await get(path)).status, 'open');
  for (const [action, expected] of [['acknowledge', 'acknowledged'], ['resolve', 'resolved']]) {
    const result = await request(path + '/' + action, { method: 'POST' });
    assert.equal(result.status, 200);
    assert.equal((await result.json()).status, expected);
  }
  assert.equal((await request(path + '/acknowledge', { method: 'POST' })).status, 409);
  const snapshot = await get('/snapshot');
  assert.equal(snapshot.stats.resolved, 1);
  assert.deepEqual(snapshot.stats, await get('/situations/statistics'));
  assert.equal(snapshot.situations[0].status, 'resolved');
  assert.equal(snapshot.events.length, 2);
});

test('HTTP envelope failures are synchronous, policy field validation runs asynchronously', async t => {
  const { request, get, post } = await start(t);
  assert.equal((await post(sample, { 'Content-Type': 'text/plain' })).status, 415);
  assert.equal((await post({ ...sample, eventId: 'bad/id' })).status, 400);
  assert.equal((await post({ ...sample, message: 'x'.repeat(33000) })).status, 413);
  assert.equal((await post({ ...sample, policyId: 'unknown' })).status, 202);
  assert.equal((await get('/events/evt-demo-1')).state, 'rejected');
  assert.equal((await request('/events/missing')).status, 404);
  assert.deepEqual(await get('/events'), []);
});

test('policy edits apply to future events, and invalid edits leave the current policy intact', async t => {
  const { request, get, post } = await start(t);
  const edit = changes => request('/policies/auth-latency', {
    method: 'PATCH', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(changes)
  });
  const changed = await edit({ enabled: true, threshold: 2000 });
  assert.equal(changed.status, 200);
  assert.equal((await changed.json()).threshold, 2000);
  assert.equal((await edit({ threshold: -1 })).status, 400);
  assert.equal((await edit({ severity: 'low' })).status, 400);
  const rules = await get('/policies');
  assert.equal(rules.find(rule => rule.id === 'auth-latency').threshold, 2000);
  assert.deepEqual((await get('/snapshot')).policies, rules);
  await post(sample);
  assert.equal((await get('/events/evt-demo-1')).outcome, 'filtered');
});

test('only loopback hosts and same-origin browser writes are accepted', async t => {
  const { base, post } = await start(t);
  const badHost = http.get(base + '/api/v1/snapshot', { headers: { Host: 'remote.invalid' } });
  const [response] = await once(badHost, 'response');
  response.resume();
  assert.equal(response.statusCode, 403);
  assert.equal((await post(sample, { Origin: 'https://remote.invalid' })).status, 403);
  assert.equal((await post(sample, { Origin: 'null' })).status, 403);
  assert.equal((await post(sample, { Origin: base })).status, 202);
});

test('the dashboard server exposes public assets only', async t => {
  const { base } = await start(t);
  const dashboard = await fetch(base + '/?source=api');
  assert.equal(dashboard.status, 200);
  assert.match(dashboard.headers.get('content-type'), /text\/html/);
  assert.equal((await fetch(base + '/charts.js')).status, 200);
  assert.equal((await fetch(base + '/fonts/inter.woff2')).status, 200);
  assert.equal((await fetch(base + '/server/index.js')).status, 404);
  assert.equal((await fetch(base + '/package.json')).status, 404);
});
