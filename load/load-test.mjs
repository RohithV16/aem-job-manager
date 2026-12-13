#!/usr/bin/env node
/**
 * F8.6: a dependency-free load/soak driver for the console API.
 *
 * It drives list (70%), detail (20%) and a dry-run action (10%) at a stated rate, records p50/p95/p99
 * and error rate, and compares the run with the console's own Prometheus counters before/after.
 * The console metrics are the source of truth: local latency is the symptom, the server's
 * `aem_jobmanager_api_calls_total` delta is the work that actually happened.
 *
 *   node load-test.mjs --duration 60 --rate 10            # smoke
 *   node load-test.mjs --duration 900 --rate 20           # load
 *   node load-test.mjs --duration 4h --rate 5             # soak
 *
 * Thresholds and the baseline live in load/README.md. Exit code 1 when a threshold is crossed, so
 * the same script can be a release gate.
 */
import http from 'node:http';
import { performance } from 'node:perf_hooks';

const args = new Map();
for (let i = 2; i < process.argv.length; i += 1) {
  const key = process.argv[i];
  if (key.startsWith('--')) args.set(key.slice(2), process.argv[i + 1]?.startsWith('--') ? 'true' : process.argv[++i] ?? 'true');
}

const BASE = process.env.AJM_LOAD_BASE ?? 'http://localhost:4502';
const USER = process.env.AJM_LOAD_USER ?? 'admin';
const PASS = process.env.AJM_LOAD_PASS ?? 'admin';
const RATE = Number(args.get('rate') ?? 5);
const DURATION = parseDuration(args.get('duration') ?? '30s');
const CONCURRENCY = Number(args.get('concurrency') ?? 16);
const API = '/apps/aem-job-manager/content/dashboard/jcr:content/api';
// Encode first, then interpolate: one value per template literal, no nesting.
const AUTH_BASE64 = Buffer.from(`${USER}:${PASS}`).toString('base64');
const AUTH = `Basic ${AUTH_BASE64}`;
const ORIGIN = new URL(BASE).origin;

const THRESHOLDS = {
  list: { p95Ms: 800 },
  detail: { p95Ms: 400 },
  action: { p95Ms: 900 },
  errorRate: 0.01,
  minServerDeltaRatio: 0.9,
};

function parseDuration(value) {
  const match = /^(\d+(?:\.\d+)?)(ms|s|m|h)?$/.exec(value);
  if (!match) throw new Error(`bad duration '${value}'`);
  const n = Number(match[1]);
  const unit = match[2] ?? 's';
  return Math.round(n * { ms: 1, s: 1000, m: 60_000, h: 3_600_000 }[unit]);
}

const agent = new http.Agent({ keepAlive: true, maxSockets: CONCURRENCY });
let cookie = '';

function request(method, path, body, headers = {}) {
  return new Promise((resolve, reject) => {
    const started = performance.now();
    const payload = body === undefined ? undefined : Buffer.from(JSON.stringify(body));
    const req = http.request(`${BASE}${path}`, {
      method,
      agent,
      headers: {
        Authorization: AUTH,
        Accept: 'application/json',
        ...(cookie ? { Cookie: cookie } : {}),
        ...(payload ? { 'Content-Type': 'application/json', 'Content-Length': payload.length } : {}),
        ...headers,
      },
    }, (res) => {
      const chunks = [];
      res.on('data', (chunk) => chunks.push(chunk));
      res.on('end', () => resolve({
        status: res.statusCode ?? 0,
        body: Buffer.concat(chunks).toString('utf8'),
        ms: performance.now() - started,
      }));
    });
    req.on('error', reject);
    req.setTimeout(10_000, () => req.destroy(new Error('request timeout')));
    if (payload) req.write(payload);
    req.end();
  });
}

function captureCookie(responseHeaders) {
  const set = responseHeaders?.['set-cookie'];
  if (!set) return;
  cookie = set.map((entry) => entry.split(';')[0]).join('; ');
}

async function csrf() {
  const tokenResponse = await new Promise((resolve, reject) => {
    const req = http.get(`${BASE}/libs/granite/csrf/token.json`, {
      agent,
      headers: { Authorization: AUTH },
    }, (res) => {
      const chunks = [];
      res.on('data', (chunk) => chunks.push(chunk));
      res.on('end', () => resolve({ headers: res.headers, body: Buffer.concat(chunks).toString('utf8') }));
    });
    req.on('error', reject);
  });
  captureCookie(tokenResponse.headers);
  return JSON.parse(tokenResponse.body).token;
}

function percentile(values, p) {
  if (values.length === 0) return null;
  const sorted = [...values].sort((a, b) => a - b);
  return sorted[Math.min(sorted.length - 1, Math.floor((p / 100) * sorted.length))];
}

async function readServerCounters() {
  const response = await request('GET', `${API}/metrics.prom`);
  const counters = {};
  for (const line of response.body.split('\n')) {
    const match = /^aem_jobmanager_api_calls_total\{([^}]*)\}\s+(\d+)/.exec(line);
    if (!match) continue;
    const operation = /operation="([^"]+)"/.exec(match[1])?.[1] ?? 'unknown';
    counters[operation] = (counters[operation] ?? 0) + Number(match[2]);
  }
  return counters;
}

const results = { list: [], detail: [], action: [] };
const statuses = new Map();
let failures = 0;
let issued = 0;

async function one(operation, token, jobId) {
  let response;
  try {
    if (operation === 'list') {
      response = await request('GET', `${API}/list.model.json?limit=25`);
    } else if (operation === 'detail') {
      if (!jobId) return;
      response = await request('GET', `${API}/detail.model.json?id=${encodeURIComponent(jobId)}`);
    } else {
      response = await request('POST', `${API}/action`, {
        action: 'STOP', jobIds: [jobId ?? 'load-probe'], reason: 'load test dry run', dryRun: true,
        requestId: crypto.randomUUID(),
      }, { 'CSRF-Token': token, Origin: ORIGIN });
    }
  } catch (error) {
    failures += 1;
    statuses.set('network', (statuses.get('network') ?? 0) + 1);
    return;
  }
  results[operation].push(response.ms);
  statuses.set(response.status, (statuses.get(response.status) ?? 0) + 1);
  // 4xx on the action stream is an expected refusal (read-only role, missing job); 5xx is a failure.
  if (response.status >= 500) failures += 1;
}

async function main() {
  const token = await csrf();
  const before = await readServerCounters();
  const listProbe = await request('GET', `${API}/list.model.json?limit=1`);
  const jobId = JSON.parse(listProbe.body)?.jobs?.[0]?.id ?? null;
  const operations = ['list', 'list', 'list', 'list', 'list', 'list', 'list', 'detail', 'detail', 'action'];

  const start = Date.now();
  let next = 0;
  const workers = Array.from({ length: CONCURRENCY }, async () => {
    for (;;) {
      const index = next++;
      const scheduledAt = start + (index / RATE) * 1000;
      if (scheduledAt > start + DURATION) return;
      const wait = scheduledAt - Date.now();
      // Both awaits are sequential on purpose: this worker owns one request slot at a time — it waits
      // until the slot's scheduled instant, then issues exactly one request. Throughput comes from the
      // CONCURRENCY worker count, not from batching here, so parallelising this loop would break the
      // pacing (and the latency numbers it reports). Requests already fail individually inside one().
      if (wait > 0) await new Promise((resolve) => setTimeout(resolve, wait));
      await one(operations[index % operations.length], token, jobId);
      issued += 1;
    }
  });
  await Promise.all(workers);
  const elapsed = (Date.now() - start) / 1000;
  const after = await readServerCounters();

  const summary = {
    targetRatePerSecond: RATE,
    elapsedSeconds: Number(elapsed.toFixed(1)),
    requests: issued,
    effectiveRatePerSecond: Number((issued / elapsed).toFixed(2)),
    errorRate: issued === 0 ? 0 : Number((failures / issued).toFixed(4)),
    latencyMs: Object.fromEntries(Object.entries(results).map(([operation, values]) => [operation, {
      count: values.length,
      p50: percentile(values, 50),
      p95: percentile(values, 95),
      p99: percentile(values, 99),
      max: values.length ? Math.max(...values) : null,
    }])),
    statusCounts: Object.fromEntries([...statuses.entries()].sort((a, b) => a[0].localeCompare(b[0]))),
    server: {
      before,
      after,
      delta: Object.fromEntries(Object.keys(after).map((operation) => [operation, (after[operation] ?? 0) - (before[operation] ?? 0)])),
      note: 'console metrics (aem_jobmanager_api_calls_total) are the source of truth for work done',
    },
  };

  const violations = [];
  for (const operation of ['list', 'detail', 'action']) {
    const p95 = summary.latencyMs[operation].p95;
    if (p95 !== null && p95 > THRESHOLDS[operation].p95Ms) {
      violations.push(`${operation} p95 ${p95.toFixed(0)}ms > ${THRESHOLDS[operation].p95Ms}ms`);
    }
  }
  if (summary.errorRate > THRESHOLDS.errorRate) {
    violations.push(`error rate ${(summary.errorRate * 100).toFixed(2)}% > ${THRESHOLDS.errorRate * 100}%`);
  }
  const serverList = summary.server.delta.list ?? 0;
  if (issued > 0 && serverList < issued * 0.7 * THRESHOLDS.minServerDeltaRatio) {
    violations.push(`server list counter delta ${serverList} is far below the issued list requests`);
  }

  console.log(JSON.stringify({ ...summary, thresholds: THRESHOLDS, violations, verdict: violations.length === 0 ? 'PASS' : 'FAIL' }, null, 2));
  agent.destroy();
  process.exitCode = violations.length === 0 ? 0 : 1;
}

// Top-level await (this is ESM). main() sets 0/1 on its own; an unexpected throw is 2.
try {
  await main();
} catch (error) {
  console.error(error);
  process.exitCode = 2;
}
