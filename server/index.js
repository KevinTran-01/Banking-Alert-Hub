'use strict';

const http = require('node:http');
const { readFile } = require('node:fs/promises');
const path = require('node:path');
const { createEngine } = require('../web/engine.js');
const { createRegistration } = require('./registration.js');

const API = '/api/v1';
const WEB_ROOT = path.join(__dirname, '..', 'web');
const assets = new Set([
  'index.html', 'style.css', 'engine.js', 'demo.js', 'app.js', 'charts.js', 'icons.js', 'icon.svg'
]);
const types = {
  '.html': 'text/html; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.js': 'text/javascript; charset=utf-8',
  '.svg': 'image/svg+xml',
  '.woff2': 'font/woff2',
  '.woff': 'font/woff'
};

function json(res, status, value) {
  res.writeHead(status, { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-store' });
  res.end(JSON.stringify(value));
}

function problem(res, status, error) {
  json(res, status, { error });
}

async function serveAsset(res, pathname) {
  const file = pathname === '/' ? 'index.html' : pathname.slice(1);
  if (!assets.has(file) && !/^fonts\/[\w.-]+\.woff2?$/.test(file)) {
    return problem(res, 404, 'Not found');
  }
  const data = await readFile(path.join(WEB_ROOT, file));
  res.writeHead(200, { 'Content-Type': types[path.extname(file)] });
  res.end(data);
}

async function readObject(req, res) {
  if (!/^application\/json(?:\s*;|$)/i.test(req.headers['content-type'] || '')) {
    return problem(res, 415, 'Expected application/json');
  }
  const chunks = [];
  let size = 0;
  for await (const chunk of req) {
    size += chunk.length;
    if (size > 32768) return problem(res, 413, 'Request exceeds 32 KiB');
    chunks.push(chunk);
  }
  let body;
  try {
    body = JSON.parse(Buffer.concat(chunks).toString('utf8'));
  } catch {
    return problem(res, 400, 'Invalid JSON');
  }
  if (!body || typeof body !== 'object' || Array.isArray(body)) {
    return problem(res, 400, 'Expected a JSON object');
  }
  return body;
}

async function register(req, res, registration) {
  const event = await readObject(req, res);
  if (!event) return;
  // Require just enough of the envelope to identify a receipt.
  if (typeof event.eventId !== 'string' || !/^[\w-]{1,128}$/.test(event.eventId)) {
    return problem(res, 400, 'Provide an eventId of 1–128 letters, digits, hyphens or underscores');
  }
  const { status, body } = registration.submit(event, req.headers['x-simulate-failure'] === 'once');
  if (status === 503) res.setHeader('Retry-After', '1');
  else res.setHeader('Location', `${API}/events/${event.eventId}`);
  json(res, status, body);
}

async function editPolicy(req, res, engine, id) {
  if (!engine.policies.some(rule => rule.id === id)) return problem(res, 404, 'Policy not found');
  const changes = await readObject(req, res);
  if (!changes) return;
  const keys = Object.keys(changes);
  if (!keys.length || keys.some(key => key !== 'enabled' && key !== 'threshold')) {
    return problem(res, 400, 'Supply enabled, threshold or both');
  }
  try {
    json(res, 200, engine.setPolicy(id, changes));
  } catch (error) {
    problem(res, 400, error.message);
  }
}

function createServer({ engine = createEngine(), ...options } = {}) {
  const registration = createRegistration(engine, options);

  async function route(req, res) {
    const { pathname } = new URL(req.url, 'http://127.0.0.1');
    const read = req.method === 'GET' || req.method === 'HEAD';
    const host = req.headers.host?.toLowerCase() || '';
    const origin = req.headers.origin;
    if (!/^(?:localhost|127\.0\.0\.1)(?::\d+)?$/.test(host) ||
        (!read && origin !== undefined && origin !== 'http://' + host)) {
      return problem(res, 403, 'Use the local dashboard origin');
    }
    if (!pathname.startsWith(API + '/')) {
      return read ? serveAsset(res, pathname) : problem(res, 405, 'Expected GET');
    }
    const resource = pathname.slice(API.length);
    if (req.method === 'POST' && resource === '/events') return register(req, res, registration);
    const policy = resource.match(/^\/policies\/([^/]+)$/);
    if (req.method === 'PATCH' && policy) return editPolicy(req, res, engine, policy[1]);
    const action = resource.match(/^\/situations\/([^/]+)\/(acknowledge|resolve)$/);
    if (req.method === 'POST' && action) {
      const [, id, operation] = action;
      if (!engine.get(id)) return problem(res, 404, 'Situation not found');
      try {
        return json(res, 200, engine.transition(id, operation));
      } catch (error) {
        return problem(res, 409, error.message);
      }
    }
    if (!read) return problem(res, 405, 'Unsupported method or operation');

    switch (resource) {
      case '/events': return json(res, 200, engine.recent());
      case '/policies': return json(res, 200, engine.policies);
      case '/situations': return json(res, 200, engine.list());
      case '/situations/statistics': return json(res, 200, engine.stats());
      case '/snapshot': return json(res, 200, {
        events: engine.recent(),
        situations: engine.list(),
        policies: engine.policies,
        stats: engine.stats()
      });
    }
    const item = resource.match(/^\/(events|situations)\/([^/]+)$/);
    if (item) {
      const value = item[1] === 'events' ? registration.receipt(item[2]) : engine.get(item[2]);
      if (value) return json(res, 200, value);
    }
    problem(res, 404, 'Not found');
  }

  const server = http.createServer((req, res) => {
    res.setHeader('X-Content-Type-Options', 'nosniff');
    route(req, res).catch(error => {
      if (res.headersSent) return res.destroy();
      if (error.code === 'ENOENT') return problem(res, 404, 'Not found');
      if (error.code === 'ERR_INVALID_URL') return problem(res, 400, 'Invalid URL');
      problem(res, 500, 'Unexpected server error');
    });
  });
  server.on('close', registration.close);
  return server;
}

if (require.main === module) {
  createServer().listen(Number(process.env.PORT || 3000), '127.0.0.1', function () {
    console.log(`Banking Event Processing Platform API dashboard  http://127.0.0.1:${this.address().port}/?source=api`);
  });
}

module.exports = { createServer };
