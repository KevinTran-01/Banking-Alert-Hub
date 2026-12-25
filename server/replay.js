'use strict';

const { randomUUID } = require('node:crypto');
const { setTimeout } = require('node:timers/promises');
const { policies } = require('../web/engine.js');

const api = `http://127.0.0.1:${Number(process.env.PORT || 3000)}/api/v1`;
const samples = [
  // Bank, region, rule, measured value, simulate a failed publication.
  ['meridian', 'us-east-1', 'auth-latency', 125],
  ['meridian', 'us-east-1', 'auth-latency', 1120],
  ['meridian', 'us-east-1', 'auth-latency', 1410, true],
  ['meridian', 'us-east-1', 'auth-latency', 1530],
  ['apex', 'us-west-2', 'transfer-errors', 8],
  ['apex', 'us-west-2', 'transfer-errors', 17],
  ['crest', 'us-east-2', 'db-connections', 96]
];

async function request(path, options) {
  const response = await fetch(api + path, options);
  const data = await response.json();
  if (!response.ok) throw new Error(data.error);
  return data;
}

async function replay() {
  const run = randomUUID().slice(0, 8);
  const ids = [];
  for (const [bank, region, policyId, value, retry] of samples) {
    const { kind, service, title, unit } = policies.find(policy => policy.id === policyId);
    const eventId = `replay-${run}-${ids.length + 1}`;
    const event = {
      eventId, bank, service, region, kind, policyId, value, environment: 'production',
      message: `${title} · ${value} ${unit}`, timestamp: new Date().toISOString()
    };
    const headers = { 'Content-Type': 'application/json' };
    if (retry) headers['X-Simulate-Failure'] = 'once';
    await request('/events', { method: 'POST', headers, body: JSON.stringify(event) });
    ids.push(eventId);
  }

  // HTTP 202 only confirms handoff. Read the final outcome of each event.
  for (let n = 0; n < 25; n++) {
    const receipts = await Promise.all(ids.map(id => request('/events/' + id)));
    if (!receipts.some(r => r.state === 'accepted' || r.state === 'retrying')) {
      console.table(receipts);
      if (receipts.some(r => r.state !== 'processed')) process.exitCode = 1;
      return;
    }
    await setTimeout(200);
  }
  throw new Error('Timed out waiting for receipts');
}

replay().catch(error => {
  console.error(`Replay failed at ${api}. ${error.message}. Start node server/index.js first.`);
  process.exitCode = 1;
});
