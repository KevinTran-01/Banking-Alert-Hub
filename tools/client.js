'use strict';

const fs = require('node:fs');
const path = require('node:path');
const { setTimeout: sleep } = require('node:timers/promises');

// Read only the values used by the client. Never pass credentials in a URL or follow redirects.
const file = path.join(__dirname, '..', '.env');
const settings = new Map();
if (fs.existsSync(file)) {
  for (const line of fs.readFileSync(file, 'utf8').split(/\r?\n/)) {
    const match = line.match(/^([A-Z]+_TOKEN|DASHBOARD_PORT)=([a-zA-Z0-9_-]+)$/);
    if (match) settings.set(match[1], match[2]);
  }
}
const port = Number(process.env.DASHBOARD_PORT || settings.get('DASHBOARD_PORT') || 8180);
if (!Number.isInteger(port) || port < 1 || port > 65535) throw new Error('Invalid DASHBOARD_PORT');
const base = `http://127.0.0.1:${port}/api/v1`;

async function api(role, route, { body, status = 200 } = {}) {
  const method = body === undefined ? 'GET' : 'POST';
  const headers = {};
  if (role) {
    const key = `${role.toUpperCase()}_TOKEN`;
    const token = process.env[key] || settings.get(key);
    if (!token) throw new Error(`Missing ${key}. Run node tools/init-env.js first.`);
    headers.Authorization = `Bearer ${token}`;
  }
  if (body !== undefined) headers['Content-Type'] = 'application/json';
  const response = await fetch(base + route, {
    method, headers, body: JSON.stringify(body), redirect: 'error', signal: AbortSignal.timeout(15000)
  });
  if (response.status !== status) {
    throw new Error(`${method} ${route} returned ${response.status}, expected ${status}`);
  }
  if (response.ok) return response.json();
  await response.body?.cancel();
}

async function waitFor(description, probe) {
  const deadline = Date.now() + 90000;
  do {
    const result = await probe();
    if (result) return result;
    await sleep(600);
  } while (Date.now() < deadline);
  throw new Error(`Timed out waiting for ${description}`);
}

function run(task) {
  task().catch(error => {
    console.error(error.message);
    console.error(`Check the local Compose services on port ${port} and the generated .env file.`);
    process.exitCode = 1;
  });
}

module.exports = { api, waitFor, run };
