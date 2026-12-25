'use strict';

const assert = require('node:assert/strict');
const { randomUUID } = require('node:crypto');
const { api, waitFor, run } = require('./client');

async function receipt(event, expected) {
  await waitFor(`${event.bank} ${event.eventId} to be ${expected}`, async () => {
    const { state } = await api(event.bank, `/events/${event.eventId}`);
    if (state === 'accepted' || state === 'retrying') return false;
    assert.equal(state, expected);
    return true;
  });
}

async function lifecycle(situation) {
  const route = `/situations/${situation.id}`;
  const steps = [['trigger', 'open'], ['acknowledge', 'acknowledged'], ['resolve', 'resolved']];
  for (const [i, [action, status]] of steps.entries()) {
    if (i) {
      const next = await api('operator', `${route}/${action}`, { body: {} });
      assert.equal(next.status, status);
    }
    const audit = await waitFor(`${situation.id} ${action} delivery`, async () => {
      const rows = await api('operator', `${route}/audit`);
      const latest = rows[i];
      if (!latest?.publishedAt || !latest.deliveryStatus) return false;
      assert.equal(latest.deliveryStatus, 'simulated');
      return latest;
    });
    assert.equal(audit.sequence, i + 1);
    assert.equal(audit.action, action);
    assert.equal(audit.actor, i ? 'operator' : 'policy-engine');
    assert.ok(audit.providerAttempts >= 1);
    const detail = await api('operator', route);
    assert.equal(detail.status, status);
    assert.equal(detail.deliveryStatus, 'simulated');
  }
  await api('operator', `${route}/acknowledge`, { body: {}, status: 409 });
}

run(async () => {
  await api(null, '/snapshot', { status: 401 });
  const policies = await api('operator', '/policies');
  const rule = policies.find(p => p.enabled && p.threshold > 0);
  assert.ok(rule, 'Smoke test needs one enabled policy with a positive threshold.');

  const service = `smoke-${randomUUID()}`;
  const first = {
    eventId: `${service}-a`, service, environment: 'test', region: 'us-east-1',
    bank: 'meridian', kind: rule.kind, policyId: rule.id, value: rule.threshold,
    message: 'Synthetic smoke observation', timestamp: new Date().toISOString()
  };
  const submit = async body => {
    const result = await api(body.bank, '/events', { body, status: 202 });
    assert.equal(result.state, 'accepted');
  };

  await api('apex', '/events', { body: first, status: 403 });
  const invalid = { ...first, eventId: `${service}-invalid`, value: -1 };
  await submit(invalid);
  await receipt(invalid, 'rejected');
  await submit(first);
  await receipt(first, 'published');
  await api('apex', `/events/${first.eventId}`, { status: 404 });
  const duplicate = await api(first.bank, '/events', { body: first });
  assert.equal(duplicate.state, 'published');

  const other = { ...first, bank: 'apex' }; // Same ID and service, different tenant.
  const second = { ...first, eventId: `${service}-b` };
  const quiet = { ...first, eventId: `${service}-quiet`, value: 0 };
  for (const event of [other, second, quiet]) {
    await submit(event);
    await receipt(event, 'published');
  }

  const snapshot = await waitFor('the decision for every valid observation', async () => {
    const data = await api('operator', '/snapshot');
    const observations = data.events.filter(e => e.service === service);
    return observations.length >= 4 && data;
  });
  const events = snapshot.events.filter(e => e.service === service);
  const situations = snapshot.situations.filter(s => s.service === service);
  assert.deepEqual(events.map(e => e.outcome).sort(), ['filtered', 'grouped', 'opened', 'opened']);
  assert.equal(events.find(e => e.eventId === quiet.eventId).situationId, null);
  assert.equal(situations.length, 2);
  assert.equal(situations.find(s => s.bank === first.bank).eventCount, 2);
  assert.equal(situations.find(s => s.bank === other.bank).eventCount, 1);
  await Promise.all(situations.map(lifecycle));
  console.log('Passed authentication, handoff, rejection, filtering, grouping, tenant isolation and all three delivery actions.');
});
