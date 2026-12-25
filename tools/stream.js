// Continuous input for the local Compose stack. Stop with Ctrl+C.
const { randomUUID } = require('node:crypto');
const { setTimeout: wait } = require('node:timers/promises');
const { api, run } = require('./client');

const banks = ['meridian', 'apex', 'crest', 'atlas', 'harbor'];
const choose = items => items[Math.floor(Math.random() * items.length)];

run(async () => {
  let batch = 0;
  let policies;
  const limit = process.argv[2] === undefined ? Infinity : Number(process.argv[2]);
  if (limit !== Infinity && (!Number.isSafeInteger(limit) || limit < 1)) {
    throw new Error('Expected a positive batch count');
  }
  while (batch < limit) {
    if (batch % 10 === 0) policies = await api('operator', '/policies');
    const spike = batch % 8 === 0;
    const incident = { bank: choose(banks), policy: choose(policies) };
    const count = 3 + Math.floor(Math.random() * 5);
    for (let i = 0; i < count; i++) {
      const alert = spike && i < 3;
      const bank = alert ? incident.bank : choose(banks);
      const rule = alert ? incident.policy : choose(policies);
      const reading = rule.threshold * (alert ? 1 + Math.random() * 0.2 : Math.random() * 0.9);
      const body = {
        eventId: randomUUID(), bank, region: bank === 'apex' ? 'us-west-2' : 'us-east-1',
        environment: 'production', service: rule.service, policyId: rule.id, kind: rule.kind,
        value: Math.min(rule.unit === '%' ? 100 : 1e12, Math.floor(reading * 100) / 100),
        message: 'Synthetic service monitor', timestamp: new Date().toISOString()
      };
      await api(bank, '/events', { body, status: 202 });
    }
    console.log(`${new Date().toISOString()} · ${count} handed off` +
      (spike ? ` · ${incident.bank} ${incident.policy.id} burst` : ''));
    batch++;
    if (batch < limit) await wait(2000);
  }
});
