// A replayable hour of synthetic activity, followed by a low-rate live tail.
(function (root, factory) {
  if (typeof module === 'object' && module.exports) module.exports = factory(require('./engine.js'));
  else root.BankingEventsDemo = factory(root.BankingEvents);
})(globalThis, function (engineModule) {
  'use strict';
  const { createEngine, banks, policies } = engineModule;

  const regions = ['us-east-1', 'us-west-2', 'us-east-2', 'eu-west-1', 'us-west-1'];
  const log = {
    'auth-latency': v => `Card authorization p95 latency · ${v} ms`,
    'transfer-errors': v => `ERROR TRANSFER_502 · Upstream rejected ${v}% of transfers`,
    'db-connections': v => `${v >= 90 ? 'WARN' : 'INFO'} ledger.pool · Connections in use ${v}%`,
    'atm-timeouts': v => `ERROR ATM_504 · Switch read timed out · ${v}/min`,
    'queue-depth': v => `Settlement jobs waiting for a worker · ${v} jobs`,
    'disk-usage': v => `${v >= 85 ? 'WARN' : 'INFO'} host.disk · /var/data is ${v}% full`,
    'sign-in': v => `ERROR SESSION_WRITE · Could not create session · ${v}/min`,
    network: v => `Wire gateway round trip · ${v} ms`
  };

  // [bank, policy, minutes ago, number of matches, time to acknowledge, time to resolve]
  const episodes = [
    [1, 4, 59, 12, 2, 6], [0, 3, 56, 7, 3, 8], [2, 0, 51, 14, 1, 7],
    [4, 7, 47, 8, 2, 4], [3, 1, 45, 16, 2, 6], [0, 5, 38, 9, 1, 4],
    [1, 2, 36, 12, 1, 6], [2, 4, 31, 11, 3, 7], [0, 7, 27, 6, 2, 5],
    [4, 3, 22, 10, 1, 8], [3, 6, 17, 7, 2, 5], [1, 5, 12, 5, 1, 5],
    [3, 5, 36, 18, 6], [1, 7, 24, 15, 4], [2, 4, 18, 10],
    [0, 6, 15, 13, 2], [3, 3, 11, 9, 4], [2, 2, 8, 16],
    [1, 1, 5, 21, 2], [0, 0, 2, 24]
  ];

  function createDemo(start = Date.now(), seed = 242) {
    // Keep fixture generation deterministic without replacing global Math.random.
    const random = () => ((seed = Math.imul(1664525, seed) + 1013904223 >>> 0) / 4294967296);
    const pick = items => items[Math.floor(random() * items.length)];
    let now = start;
    let sequence = 0;
    const engine = createEngine({ clock: () => now });
    const timeline = [];

    function sample(policy, bank, value, at) {
      return {
        eventId: 'demo-' + (++sequence).toString(36).padStart(5, '0'),
        timestamp: new Date(at).toISOString(), bank: bank.id,
        environment: 'production', region: regions[banks.indexOf(bank)], service: policy.service,
        kind: policy.kind, policyId: policy.id, value,
        message: log[policy.id](value)
      };
    }

    function normal(policy) {
      const value = Math.floor(policy.threshold * (0.06 + random() * 0.82));
      return sample(policy, pick(banks), Math.max(1, value), now);
    }

    // Each marker produces an actual engine transition, including historical resolutions.
    for (const [bank, p, age, count, ack, resolve] of episodes) {
      const first = start - age * 60000;
      const length = (resolve || age) * 60000 - 6000;
      const policy = policies[p];
      let situationId;
      for (let n = 0; n < count; n++) {
        const at = first + Math.round(length * n / (count - 1));
        const ceiling = policy.unit === '%' ? 100 : policy.threshold * 2.5;
        const value = Math.round(policy.threshold + random() * (ceiling - policy.threshold));
        const event = sample(policy, banks[bank], value, at);
        timeline.push({ at, run: () => { situationId = engine.ingest(event).situationId; } });
      }
      if (ack) timeline.push({ at: first + ack * 60000, run: () => engine.transition(situationId, 'acknowledge') });
      if (resolve) timeline.push({ at: first + resolve * 60000, run: () => engine.transition(situationId, 'resolve') });
    }

    const byKind = ['telemetry', 'system', 'error'].map(kind => policies.filter(p => p.kind === kind));
    for (let i = 0; i < 120; i++) {
      const peak = (center, width) => Math.exp(-Math.pow((i - center) / width, 2));
      const load = 0.5 + 0.2 * Math.sin(i * 0.38) + 0.3 * Math.sin(i * 0.103);
      const surge = peak(19, 2.5) + 0.55 * peak(34, 2) + 1.35 * peak(48, 2.4) +
        0.8 * peak(63, 3) + peak(86, 2) + 0.62 * peak(98, 3) + 1.15 * peak(111, 2);
      const rates = [
        10 + load * 11 + random() * 7 + surge * 23,
        3 + load * 5 + random() * 4 + surge * 8 + peak(73, 2) * 9,
        random() * 2.5 + surge * 3.5 + peak(31, 1.8) * 6 + peak(109, 1.7) * 5
      ];
      rates.forEach((rate, index) => {
        for (let j = 0; j < Math.round(rate); j++) {
          const at = start - 3600000 + i * 30000 + Math.floor(random() * 30000);
          const policy = pick(byKind[index]);
          timeline.push({ at, run: () => engine.ingest(normal(policy)) });
        }
      });
    }
    timeline.sort((a, b) => a.at - b.at);
    for (const entry of timeline) {
      now = entry.at;
      entry.run();
    }
    now = start;

    function tick(time) {
      now = time;
      const current = engine.policies;
      const active = engine.list().filter(s => s.status !== 'resolved' && time - Date.parse(s.lastSeen) < 300000);
      if (active.length && random() < 0.13) {
        const s = pick(active);
        const p = current.find(p => p.id === s.policyId);
        engine.ingest(sample(p, banks.find(b => b.id === s.bank), p.threshold, time));
      } else {
        engine.ingest(normal(pick(policies)));
      }
      engine.ingest(normal(pick(policies)));
    }

    function simulate(bankId, policyId, value, count, time) {
      now = time;
      const bank = banks.find(b => b.id === bankId);
      const policy = engine.policies.find(p => p.id === policyId);
      let result;
      for (let i = 0; i < count; i++) {
        const receipt = engine.ingest(sample(policy, bank, value, time));
        if (!i) result = receipt;
      }
      return result;
    }

    return { engine, tick, simulate, transition(id, action, time) {
      now = time;
      return engine.transition(id, action);
    }};
  }
  return { createDemo };
});
