'use strict';

const { validateEvent } = require('../web/engine.js');

// The HTTP layer only hands off work. Receipts are metadata, never a replay log.
// This demo loses in-flight events and failed sends if the process exits.
function createRegistration(engine, { capacity = 64, retryMs = 1000 } = {}) {
  const active = new Map();
  const completed = new Map();
  const outbox = new Map();
  const receipt = id => active.get(id) || completed.get(id);

  function finish(id, result) {
    completed.set(id, { ...active.get(id), ...result });
    active.delete(id);
    if (completed.size > 500) completed.delete(completed.keys().next().value);
  }

  function publish(event, simulateFailure) {
    const id = event.eventId;
    const job = active.get(id);
    job.attempts++;

    // Simulate a broker outage before the consumer can see this event.
    // Nothing enters the retry outbox until a publication fails.
    if (simulateFailure) {
      job.state = 'retrying';
      const timer = setTimeout(() => {
        const retry = outbox.get(id);
        outbox.delete(id);
        publish(retry.event, false);
      }, retryMs);
      outbox.set(id, { event, timer });
      return;
    }

    try {
      const { outcome, situationId } = engine.ingest(event);
      finish(id, { state: 'processed', outcome, situationId });
    } catch (error) {
      // A consumer error is distinct from a failed publish.
      finish(id, { state: 'failed', error: error.message });
    }
  }

  function submit(input, simulateFailure = false) {
    const id = input.eventId;
    const existing = receipt(id);
    if (existing) return { status: 200, body: existing };
    if (active.size >= capacity) return { status: 503, body: { error: 'Registration busy. Retry later.' } };

    const job = { eventId: id, state: 'accepted', attempts: 0 };
    active.set(id, job);
    setImmediate(() => {
      if (!active.has(id)) return;
      let event;
      try {
        event = validateEvent(input);
      } catch (error) {
        finish(id, { state: 'rejected', error: error.message });
        return;
      }
      publish(event, simulateFailure);
    });
    return { status: 202, body: { ...job } };
  }

  function close() {
    for (const { timer } of outbox.values()) clearTimeout(timer);
    outbox.clear();
    active.clear();
  }

  return { submit, receipt, close };
}

module.exports = { createRegistration };
