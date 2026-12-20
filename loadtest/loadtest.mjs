// Closed-loop HTTP load generator for the Virtual Threads + HikariCP lab.
// Usage:
//   node loadtest.mjs --url http://127.0.0.1:8080/api/s1/io --concurrency 300 \
//     --warmup 5 --duration 15 --out results/raw/s1-platform.json
import http from 'node:http';
import fs from 'node:fs';
import path from 'node:path';

function arg(name, def) {
  const i = process.argv.indexOf(`--${name}`);
  return i >= 0 && i + 1 < process.argv.length ? process.argv[i + 1] : def;
}

const targetUrl = arg('url', 'http://127.0.0.1:8080/api/s1/io');
const concurrency = parseInt(arg('concurrency', '300'), 10);
const warmupSec = parseFloat(arg('warmup', '5'));
const durationSec = parseFloat(arg('duration', '15'));
const outPath = arg('out', '');
const base = new URL(targetUrl);
const statsUrl = arg('stats', `${base.protocol}//${base.host}/api/stats`);
const requestTimeoutMs = parseInt(arg('timeoutMs', '60000'), 10);

const agent = new http.Agent({
  keepAlive: true,
  maxSockets: concurrency,
  maxFreeSockets: concurrency,
  scheduling: 'fifo',
});
const statsAgent = new http.Agent({ keepAlive: true, maxSockets: 1 });

function httpGet(urlStr, useAgent) {
  return new Promise((resolve, reject) => {
    const u = new URL(urlStr);
    const req = http.request(
      {
        agent: useAgent,
        method: 'GET',
        hostname: u.hostname,
        port: u.port || 80,
        path: u.pathname + u.search,
        headers: { accept: 'application/json', connection: 'keep-alive' },
      },
      (res) => {
        const chunks = [];
        res.on('data', (c) => chunks.push(c));
        res.on('end', () => {
          resolve({ status: res.statusCode, body: Buffer.concat(chunks).toString('utf8') });
        });
      },
    );
    req.setTimeout(requestTimeoutMs, () => {
      req.destroy(new Error('CLIENT_TIMEOUT'));
    });
    req.on('error', (err) => reject(err));
    req.end();
  });
}

async function requestOnce() {
  const started = performance.now();
  try {
    const res = await httpGet(targetUrl, agent);
    const latencyMs = performance.now() - started;
    let errorKind = null;
    if (res.status !== 200) {
      try {
        const parsed = JSON.parse(res.body);
        errorKind = parsed.error || `HTTP_${res.status}`;
      } catch {
        errorKind = `HTTP_${res.status}`;
      }
    }
    return { ok: res.status === 200, status: res.status, latencyMs, errorKind };
  } catch (err) {
    return {
      ok: false,
      status: 0,
      latencyMs: performance.now() - started,
      errorKind: err.code || err.message || 'ERR',
    };
  }
}

function percentile(sorted, p) {
  if (sorted.length === 0) return null;
  const idx = (sorted.length - 1) * p;
  const lo = Math.floor(idx);
  const hi = Math.ceil(idx);
  const v = sorted[lo] + (sorted[hi] - sorted[lo]) * (idx - lo);
  return Math.round(v * 100) / 100;
}

function statsSummary(latencies) {
  if (latencies.length === 0) return null;
  const sorted = [...latencies].sort((a, b) => a - b);
  const sum = sorted.reduce((a, b) => a + b, 0);
  return {
    avg: Math.round((sum / sorted.length) * 100) / 100,
    min: Math.round(sorted[0] * 100) / 100,
    p50: percentile(sorted, 0.5),
    p95: percentile(sorted, 0.95),
    p99: percentile(sorted, 0.99),
    max: Math.round(sorted[sorted.length - 1] * 100) / 100,
  };
}

async function fetchStats() {
  try {
    const res = await httpGet(statsUrl, statsAgent);
    if (res.status !== 200) return null;
    return JSON.parse(res.body);
  } catch {
    return null;
  }
}

const state = { measuring: false, stop: false };
const records = [];
const drainRecords = [];
const statusCounts = {};
const errorKinds = {};

function record(r) {
  records.push(r);
  statusCounts[r.status] = (statusCounts[r.status] || 0) + 1;
  if (!r.ok) {
    const k = r.errorKind || 'UNKNOWN';
    errorKinds[k] = (errorKinds[k] || 0) + 1;
  }
}

async function worker() {
  while (!state.stop) {
    const inMeasure = state.measuring;
    const res = await requestOnce();
    if (inMeasure) {
      const doneAt = performance.now();
      if (state.measuring) {
        res.completedAt = doneAt;
        record(res);
      } else {
        // started inside the window but finished after it closed: count it as
        // started-in-window work (steady-state throughput), not as window completion
        res.completedAt = doneAt;
        drainRecords.push(res);
      }
    }
  }
}

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

async function main() {
  const workerPromises = [];
  for (let i = 0; i < concurrency; i++) workerPromises.push(worker());

  // warmup
  await sleep(warmupSec * 1000);

  // snapshot server counters right before the measurement window
  const statsBefore = await fetchStats();

  // measurement
  const measureStart = performance.now();
  state.measuring = true;
  const samples = [];
  let polling = true;
  const poller = (async () => {
    while (polling) {
      const s = await fetchStats();
      if (s && s.hikari) {
        samples.push({
          tMs: Math.round(performance.now() - measureStart),
          active: s.hikari.active,
          idle: s.hikari.idle,
          pending: s.hikari.pending,
          total: s.hikari.total,
        });
      }
      await sleep(200);
    }
  })();

  await sleep(durationSec * 1000);
  const stopAt = performance.now();
  state.measuring = false;
  polling = false;
  await poller;
  const statsAfter = await fetchStats();
  state.stop = true;
  await Promise.all(workerPromises);
  const drainMs = performance.now() - stopAt;
  const actualDurationSec = durationSec;

  const successRecords = records.filter((r) => r.ok);
  const failedRecords = records.filter((r) => !r.ok);
  const drainSuccess = drainRecords.filter((r) => r.ok).length;
  const drainFailed = drainRecords.length - drainSuccess;
  const lat = successRecords.map((r) => r.latencyMs);
  const failedLat = failedRecords.map((r) => r.latencyMs);
  const startedTotal = records.length + drainRecords.length;
  const startedSuccess = successRecords.length + drainSuccess;
  const startedFailed = failedRecords.length + drainFailed;
  const startedStatusCounts = { ...statusCounts };
  for (const r of drainRecords) {
    const k = String(r.status);
    startedStatusCounts[k] = (startedStatusCounts[k] || 0) + 1;
  }
  const startedErrorKinds = { ...errorKinds };
  for (const r of drainRecords) {
    if (!r.ok) {
      const k = r.errorKind || 'UNKNOWN';
      startedErrorKinds[k] = (startedErrorKinds[k] || 0) + 1;
    }
  }

  const pendingValues = samples.map((s) => s.pending ?? 0);
  const activeValues = samples.map((s) => s.active ?? 0);

  const deltaCounters = {};
  if (statsBefore && statsAfter) {
    const keys = new Set([
      ...Object.keys(statsBefore.counters || {}),
      ...Object.keys(statsAfter.counters || {}),
    ]);
    for (const k of keys) {
      deltaCounters[k] = (statsAfter.counters[k] || 0) - (statsBefore.counters[k] || 0);
    }
  }

  const result = {
    meta: {
      url: targetUrl,
      concurrency,
      warmupSec,
      durationSec,
      actualDurationSec: Math.round(actualDurationSec * 1000) / 1000,
      drainMsAfterWindow: Math.round(drainMs),
      drainedButNotCounted: drainRecords.length,
      virtualEnabled: statsAfter?.virtualEnabled ?? null,
      hikariConfig: statsAfter?.hikari
        ? {
            maximumPoolSize: statsAfter.hikari.maximumPoolSize,
            connectionTimeoutMs: statsAfter.hikari.connectionTimeoutMs,
          }
        : null,
      startedAtIso: new Date(Date.now() - (warmupSec + actualDurationSec) * 1000).toISOString(),
      completedAtIso: new Date().toISOString(),
    },
    summary: {
      completed: records.length,
      success: successRecords.length,
      failed: failedRecords.length,
      successRatePct:
        records.length > 0
          ? Math.round((successRecords.length / records.length) * 10000) / 100
          : 0,
      // primary throughput: every request started inside the window (including the
      // in-flight tail drained right after it) divided by the window length
      startedInWindow: startedTotal,
      startedSuccess,
      startedFailed,
      successRatePctStarted:
        startedTotal > 0 ? Math.round((startedSuccess / startedTotal) * 10000) / 100 : 0,
      successThroughputRps: Math.round((startedSuccess / actualDurationSec) * 100) / 100,
      totalThroughputRps: Math.round((startedTotal / actualDurationSec) * 100) / 100,
      windowCompletedThroughputRps: Math.round((successRecords.length / actualDurationSec) * 100) / 100,
      successLatencyMs: statsSummary(lat),
      failedLatencyMs: statsSummary(failedLat),
      statusCounts: startedStatusCounts,
      errorKinds: startedErrorKinds,
      windowCompletedStatusCounts: statusCounts,
    },
    server: {
      statsBefore: statsBefore?.hikari ?? null,
      statsAfter: statsAfter?.hikari ?? null,
      deltaCounters,
      sampleCount: samples.length,
      maxActive: activeValues.length ? Math.max(...activeValues) : null,
      avgActive: activeValues.length
        ? Math.round((activeValues.reduce((a, b) => a + b, 0) / activeValues.length) * 100) / 100
        : null,
      maxPending: pendingValues.length ? Math.max(...pendingValues) : null,
      avgPending: pendingValues.length
        ? Math.round((pendingValues.reduce((a, b) => a + b, 0) / pendingValues.length) * 100) / 100
        : null,
      pendingSamples: samples.length > 40 ? samples.filter((_, i) => i % 5 === 0) : samples,
    },
  };

  if (outPath) {
    fs.mkdirSync(path.dirname(outPath), { recursive: true });
    fs.writeFileSync(outPath, JSON.stringify(result, null, 2));
  }
  console.log(
    JSON.stringify(
      {
        url: targetUrl,
        virtualEnabled: result.meta.virtualEnabled,
        completed: result.summary.completed,
        success: result.summary.success,
        failed: result.summary.failed,
        startedInWindow: result.summary.startedInWindow,
        startedSuccess: result.summary.startedSuccess,
        startedFailed: result.summary.startedFailed,
        successThroughputRps: result.summary.successThroughputRps,
        totalThroughputRps: result.summary.totalThroughputRps,
        latency: result.summary.successLatencyMs,
        errorKinds: result.summary.errorKinds,
        statusCounts: result.summary.statusCounts,
        hikari: result.server.statsAfter,
        hikariDelta: deltaCounters,
        maxPending: result.server.maxPending,
        avgPending: result.server.avgPending,
        actualDurationSec: result.meta.actualDurationSec,
        out: outPath,
      },
      null,
      2,
    ),
  );
  agent.destroy();
  statsAgent.destroy();
}

main().catch((err) => {
  console.error(err);
  process.exit(1);
});
