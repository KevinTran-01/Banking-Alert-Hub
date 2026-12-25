'use strict';

const { randomUUID } = require('node:crypto');
const { api, waitFor, run } = require('./client');

const banks = ['meridian', 'apex', 'crest', 'atlas', 'harbor'];

// Each incident spans three observations 30 seconds apart. Other samples stay below threshold.
const episodes = [
  [49, 'atlas', 'disk-usage'], [58, 'apex', 'network'], [72, 'crest', 'queue-depth'],
  [84, 'meridian', 'sign-in'], [95, 'atlas', 'atm-timeouts'], [102, 'crest', 'db-connections'],
  [109, 'apex', 'transfer-errors'], [117, 'meridian', 'auth-latency']
];

run(async () => {
  const policies = await api('operator', '/policies');
  const prefix = `replay-${randomUUID()}-`;
  const start = Date.now() - 3590000;
  for (let i = 0; i < 120; i++) {
    const episode = episodes.find(([index]) => i >= index && i < index + 3);
    const bank = episode ? episode[1] : banks[i % banks.length];
    const policy = episode ? policies.find(p => p.id === episode[2]) : policies[i % policies.length];
    if (!policy) throw new Error('Expected the eight seed policies.');
    const value = episode ? policy.threshold : Math.floor(policy.threshold * ((i % 9) + 1) / 10);
    const body = {
      eventId: prefix + i, bank, service: policy.service, environment: 'production',
      region: bank === 'apex' ? 'us-west-2' : 'us-east-1', kind: policy.kind, policyId: policy.id,
      value, message: `Synthetic ${policy.kind} reading`, timestamp: new Date(start + i * 30000).toISOString()
    };
    await api(bank, '/events', { body, status: 202 });
  }

  const rows = await waitFor('all 120 replay events in the dashboard', async () => {
    const snapshot = await api('operator', '/snapshot');
    const events = snapshot.events.filter(e => e.eventId.startsWith(prefix));
    return events.length === 120 && events;
  });
  const matches = rows.filter(e => e.situationId);
  const situations = new Set(matches.map(e => e.situationId));
  console.log(`${rows.length} events · ${rows.length - matches.length} filtered · ${matches.length} alerts · ${situations.size} situations`);
});
