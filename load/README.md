# Load and soak profile (F8.6)

One dependency-free driver, three profiles, thresholds written down here and enforced by the script's
exit code. The console's own Prometheus counters are the source of truth for work performed; the
client-side latency is the symptom.

## Profiles

| Profile | Command | Purpose |
| --- | --- | --- |
| smoke | `node load/load-test.mjs --duration 30s --rate 5` | proves wiring, no thresholds tuned for volume |
| load | `node load/load-test.mjs --duration 15m --rate 20` | steady-state p95 and error rate |
| soak | `node load/load-test.mjs --duration 4h --rate 5` | heap growth / sample-store growth; watch JFR |

Mix: 70% list (`list.model.json?limit=25`), 20% detail (the first job on the instance), 10% action
(a `dryRun` STOP). A dry run exercises CSRF, the read-only/tier gate, job resolution and policy
without writing; on the shipped `readOnlyMode=true` configuration a non-dry-run action is expected to
be refused and is not what this profile measures.

Environment: `AJM_LOAD_BASE` (default `http://localhost:4502`), `AJM_LOAD_USER`, `AJM_LOAD_PASS`,
`--concurrency` (default 16).

## Acceptance thresholds

| Signal | Threshold | Why |
| --- | --- | --- |
| list p95 | ≤ 800 ms | list is the page every operator refreshes; 25 rows on the SDK |
| detail p95 | ≤ 400 ms | one job plus phases/log; no scan |
| action (dry run) p95 | ≤ 900 ms | policy per item + audit-free plan |
| error rate | ≤ 1% | 5xx and network failures; a 4xx refusal is not an error |
| server counter delta | ≥ 63% of issued list requests | proves the server actually did the work; catches a proxy/cache answering instead |

A deliberate N+1 in the list path shows up as list p95 crossing 800 ms while the server counter keeps
climbing — the two numbers together distinguish "slow server" from "slow client".

## Baseline recorded 2026-12-11 (IST)

Local AEM SDK, author, 9 jobs, `readOnlyMode=true`, 49 requests / 8.1 s (~6/s):

| op | count | p50 | p95 | p99 |
| --- | --- | --- | --- | --- |
| list | 34 | 11 ms | 50 ms | 50 ms |
| detail | 10 | 14 ms | 38 ms | 38 ms |
| action (dry run) | 4 | 11 ms | 14 ms | 14 ms |

Error rate 0%; statuses `{200: 49}`; server deltas `list 36, detail 10, action 4`. Verdict PASS.
Re-record this table when the hardware or the SDK changes; do not raise a threshold to make a
regression pass.
