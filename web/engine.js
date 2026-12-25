// The local API and the standalone browser demo run the same policy engine.
(function (root, factory) {
  if (typeof module === 'object' && module.exports) module.exports = factory();
  else root.BankingEvents = factory();
})(globalThis, function () {
  'use strict';

  const WINDOW_MS = 5 * 60 * 1000;
  const banks = Object.freeze([
    { id: 'meridian', name: 'Meridian Bank' },
    { id: 'apex', name: 'Apex Financial' },
    { id: 'crest', name: 'Crest Union' },
    { id: 'atlas', name: 'Atlas Bank' },
    { id: 'harbor', name: 'Harbor Trust' }
  ].map(Object.freeze));

  function rule(id, title, kind, service, threshold, unit, severity) {
    return Object.freeze({ id, title, kind, service, threshold, unit, severity, enabled: true });
  }

  const policies = Object.freeze([
    rule('auth-latency', 'Card authorization latency', 'telemetry', 'card-auth', 800, 'ms', 'critical'),
    rule('transfer-errors', 'Elevated transfer failure rate', 'error', 'transfers-api', 5, '%', 'critical'),
    rule('db-connections', 'Database connection saturation', 'system', 'core-ledger', 90, '%', 'high'),
    rule('atm-timeouts', 'ATM gateway timeouts', 'error', 'atm-gateway', 10, '/min', 'high'),
    rule('queue-depth', 'Settlement queue backlog', 'telemetry', 'settlement', 500, 'jobs', 'medium'),
    rule('disk-usage', 'High disk utilization', 'system', 'reporting-db', 85, '%', 'medium'),
    rule('sign-in', 'Sign-in service errors', 'error', 'online-banking', 8, '/min', 'high'),
    rule('network', 'Interbank network latency', 'telemetry', 'wire-gateway', 350, 'ms', 'medium')
  ]);

  function requireText(value, field, limit = 128) {
    if (typeof value !== 'string' || !value.trim() || value.length > limit) {
      throw new TypeError(`${field} must contain 1 to ${limit} characters`);
    }
    return value.trim();
  }

  function normalizeTime(value) {
    // Date.parse alone accepts ambiguous local times and rolls February 30 into March.
    const format = /^\d{4}-\d\d-\d\dT(?:[01]\d|2[0-3]):[0-5]\d:[0-5]\d(?:\.\d+)?(?:Z|[+-]\d\d:\d\d)$/;
    if (typeof value !== 'string' || !format.test(value) || !Number.isFinite(Date.parse(value)) ||
        new Date(value.slice(0, 10)).toISOString().slice(0, 10) !== value.slice(0, 10)) {
      throw new TypeError('timestamp must be an ISO 8601 date and time with a time zone');
    }
    return new Date(value).toISOString();
  }

  function validateEvent(input) {
    if (!input || typeof input !== 'object') throw new TypeError('Expected an event object');
    const event = {};
    for (const field of ['eventId', 'bank', 'service', 'environment', 'region', 'kind', 'policyId']) {
      event[field] = requireText(input[field], field);
    }
    if (!banks.some(bank => bank.id === event.bank)) throw new TypeError('Unknown bank');
    const policy = policies.find(rule => rule.id === event.policyId);
    if (!policy) throw new TypeError('Unknown policyId');
    if (policy.kind !== event.kind) throw new TypeError('kind must match the policy');
    if (!Number.isFinite(input.value) || input.value < 0) {
      throw new TypeError('value must be a finite, non-negative number');
    }
    event.value = input.value;
    event.message = requireText(input.message, 'message', 1024);
    event.timestamp = normalizeTime(input.timestamp);
    return event;
  }

  function snapshot(situation) {
    return { ...situation, events: situation.events.slice() };
  }

  function createEngine({ clock = Date.now, maxEvents = 5000, maxSituations = 500, maxIds = 20000 } = {}) {
    for (const limit of [maxEvents, maxSituations, maxIds]) {
      if (!Number.isSafeInteger(limit) || limit < 1) throw new RangeError('Invalid retention limit');
    }
    const rules = new Map(policies.map(policy => [policy.id, policy]));
    const seen = new Map();
    const situations = new Map();
    const events = [];
    const counts = { events: 0, alerts: 0, duplicates: 0, filtered: 0 };
    let nextId = 1042;

    function setPolicy(id, changes) {
      const current = rules.get(id);
      if (!current) throw new Error('Unknown policy');
      const { threshold = current.threshold, enabled = current.enabled } = changes;
      if (!Number.isFinite(threshold) || threshold < 0 || typeof enabled !== 'boolean') {
        throw new TypeError('Expected a non-negative threshold and a boolean enabled flag');
      }
      const updated = Object.freeze({ ...current, threshold, enabled });
      rules.set(id, updated);
      return updated;
    }

    function findMatch(event) {
      // A late observation can extend either end of an existing interval by up
      // to five minutes. If it bridges two intervals, keep both IDs and attach
      // it to the most recently active match. Resolved situations stay closed.
      const time = Date.parse(event.timestamp);
      let match;
      for (const s of situations.values()) {
        if (s.status === 'resolved' || s.bank !== event.bank || s.service !== event.service ||
            s.environment !== event.environment || s.region !== event.region || s.policyId !== event.policyId) continue;
        if (time < Date.parse(s.firstSeen) - WINDOW_MS || time > Date.parse(s.lastSeen) + WINDOW_MS) continue;
        if (!match || s.lastSeen > match.lastSeen) match = s;
      }
      return match;
    }

    function open(event, policy) {
      const { bank, service, environment, region, policyId, timestamp } = event;
      const situation = {
        id: `SIT-${nextId++}`, bank, service, environment, region, policyId,
        title: policy.title, severity: policy.severity, status: 'open', deliveryStatus: 'simulated',
        firstSeen: timestamp, lastSeen: timestamp, acknowledgedAt: null, resolvedAt: null,
        eventCount: 0, events: []
      };
      // Prefer evicting closed records when this in-memory demo fills up.
      if (situations.size >= maxSituations) {
        const closed = [...situations.values()].find(s => s.status === 'resolved');
        situations.delete(closed?.id ?? situations.keys().next().value);
      }
      situations.set(situation.id, situation);
      return situation;
    }

    function ingest(input) {
      const event = validateEvent(input);
      if (seen.has(event.eventId)) {
        counts.duplicates++;
        return { outcome: 'duplicate', situationId: seen.get(event.eventId) };
      }
      const policy = rules.get(event.policyId);
      let situation;
      let outcome = 'filtered';
      if (policy.enabled && event.value >= policy.threshold) {
        situation = findMatch(event);
        outcome = situation ? 'grouped' : 'opened';
        if (!situation) situation = open(event, policy);
      }

      const situationId = situation?.id ?? null;
      const record = Object.freeze({ ...event, outcome, situationId });
      seen.set(event.eventId, situationId);
      if (seen.size > maxIds) seen.delete(seen.keys().next().value);
      events.push(record);
      if (events.length > maxEvents) events.shift();
      counts.events++;
      if (situation) {
        counts.alerts++;
        if (event.timestamp < situation.firstSeen) situation.firstSeen = event.timestamp;
        if (event.timestamp > situation.lastSeen) situation.lastSeen = event.timestamp;
        situation.eventCount++;
        situation.events.unshift(record);
        if (situation.events.length > 20) situation.events.pop();
      } else {
        counts.filtered++;
      }
      return { outcome, situationId };
    }

    function transition(id, action) {
      const s = situations.get(id);
      if (!s) throw new Error('Unknown situation');
      const now = new Date(clock()).toISOString();
      if (action === 'acknowledge' && s.status === 'open') {
        s.status = 'acknowledged';
        s.acknowledgedAt = now;
      } else if (action === 'resolve' && s.status !== 'resolved') {
        s.status = 'resolved';
        s.resolvedAt = now;
      } else {
        throw new Error(`Cannot ${action} a situation with status ${s.status}`);
      }
      return snapshot(s);
    }

    function stats() {
      const rows = [...situations.values()];
      // Each retained situation contributes at most one duration to each mean.
      function meanSeconds(field) {
        const samples = rows.filter(s => s[field] && s[field] >= s.firstSeen);
        if (!samples.length) return null;
        const sum = samples.reduce((ms, s) => ms + Date.parse(s[field]) - Date.parse(s.firstSeen), 0);
        return sum / samples.length / 1000;
      }
      const result = {
        ...counts, total: rows.length, open: 0, acknowledged: 0, resolved: 0, active: 0, critical: 0,
        bySeverity: { critical: 0, high: 0, medium: 0 },
        meanAcknowledgementSeconds: meanSeconds('acknowledgedAt'),
        meanResolutionSeconds: meanSeconds('resolvedAt')
      };
      for (const s of rows) {
        result[s.status]++;
        result.bySeverity[s.severity]++;
        if (s.status !== 'resolved') {
          result.active++;
          if (s.severity === 'critical') result.critical++;
        }
      }
      return result;
    }

    return {
      ingest, transition, setPolicy, stats,
      get policies() { return [...rules.values()]; },
      get(id) { return situations.has(id) ? snapshot(situations.get(id)) : undefined; },
      list() {
        return [...situations.values()]
          .sort((a, b) => b.lastSeen.localeCompare(a.lastSeen) || b.firstSeen.localeCompare(a.firstSeen))
          .map(snapshot);
      },
      recent() { return events.slice().reverse(); }
    };
  }

  return { createEngine, validateEvent, policies, banks };
});
