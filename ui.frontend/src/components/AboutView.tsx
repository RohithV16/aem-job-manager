import { AlertTriangle, BookOpen, Copy, Download, ExternalLink, ShieldCheck } from 'lucide-react';
import { useState } from 'react';
import { resolveApiBase } from '../api/client';
import type { Diagnostics, Health, Meta, QueueBoard } from '../api/types';
import { useDiagnostics, useHealth, useQueue } from '../hooks';
import { copyText } from '../lib/clipboard';
import { notifyToast } from '../lib/toastStore';
import { environmentBanner, isMutable, linkEnabled, linkHref, linkReason, probeUnknown, profileLabel, readinessTone } from '../lib/topology';
import { formatDrainEta, formatDuration, formatRate, formatRatio, healthTone, sloLabel } from '../lib/observability';

function readinessPillClass(tone: string): string {
  if (tone === 'fail') return 'ajm-pill ajm-pill--failed';
  if (tone === 'warn') return 'ajm-pill ajm-pill--queued';
  return 'ajm-pill ajm-pill--succeeded';
}

function consolePillClass(status: string | null | undefined): string {
  const tone = healthTone(status);
  if (tone === 'ok') return 'ajm-pill ajm-pill--succeeded';
  if (tone === 'bad') return 'ajm-pill ajm-pill--failed';
  if (tone === 'warn') return 'ajm-pill ajm-pill--queued';
  return 'ajm-pill ajm-pill--neutral';
}

function diagnosticsButtonLabel(isFetching: boolean, hasData: boolean): string {
  if (isFetching) return 'Running…';
  if (hasData) return 'Run again';
  return 'Run diagnostics';
}

function auditProbeResidue(probe: Diagnostics['audit']['probe']): string {
  if (probe.residue === true) return 'residue left behind';
  if (probe.residue === false) return 'no residue';
  return 'read-only probe, nothing written';
}

function serviceUserLabel(serviceUser: {
  allResolved?: boolean;
  split?: Array<{ role: string; subservice: string; resolved?: boolean; user?: string | null; error?: string }>;
} | undefined): string {
  const split = serviceUser?.split ?? [];
  if (split.length === 0) {
    return serviceUser?.allResolved === false ? 'unresolved' : 'resolved';
  }
  const resolved = split.filter((row) => row.resolved && row.user);
  if (resolved.length === split.length) {
    const users = [...new Set(resolved.map((row) => row.user))].filter(Boolean).join(', ');
    return `${users || 'resolved'} (${resolved.length}/${split.length} subservices resolved)`;
  }
  const missing = split.filter((row) => !row.resolved)
    .map((row) => row.subservice || row.role || 'unknown subservice');
  return `unresolved (${resolved.length}/${split.length} subservices resolved: ${missing.join(', ')})`;
}

function ReadinessSection({
  meta,
  report,
}: Readonly<{ meta: Meta; report: Health['readiness'] }>) {
  const tone = readinessTone(report);
  return (
    <section className="ajm-panel" data-readiness-status={tone}>
      <h2>Readiness</h2>
      <dl className="ajm-kv">
        <div>
          <dt>Doctor</dt>
          <dd>
            <span className={readinessPillClass(tone)} data-readiness-status={tone}>
              {report ? report.status : 'CHECKING'}
            </span>
          </dd>
        </div>
        <div><dt>Deployment</dt><dd>{profileLabel(meta)} · tier {meta.topology?.tier ?? 'unknown'}</dd></div>
        <div><dt>Instance</dt><dd>{meta.topology?.detail ?? 'not reported'}</dd></div>
        <div><dt>Environment</dt><dd className="ajm-mono">{environmentLabel(meta.environment)}</dd></div>
      </dl>
      {report ? (
        <ul className="ajm-api-list ajm-readiness">
          {report.checks.map((check) => (
            <li key={check.id} data-readiness-check={check.id} data-readiness-row={check.status}>
              <code>{check.label}</code>
              <span>
                <strong className={`ajm-readiness__status ajm-readiness__status--${check.status.toLowerCase()}`}>{check.status}</strong>{' '}
                {check.detail}
                {check.fix ? <em className="ajm-muted"> Fix: {check.fix}</em> : null}
              </span>
            </li>
          ))}
        </ul>
      ) : (
        <p className="ajm-muted">The readiness doctor has not answered yet.</p>
      )}
      <p className="ajm-muted">
        A broken group name or an unwritable audit path is a named FAIL row here instead of a 403 on
        the first write.
      </p>
    </section>
  );
}

function ConsoleHealthSection({
  consoleHealth,
}: Readonly<{ consoleHealth: Health['console'] }>) {
  return (
    <section className="ajm-panel" data-console-health-status={consoleHealth?.status ?? 'LOADING'}>
      <h2>Console health</h2>
      <dl className="ajm-kv">
        <div>
          <dt>Status</dt>
          <dd>
            <span className={consolePillClass(consoleHealth?.status)} data-console-health-status={consoleHealth?.status ?? 'LOADING'}>
              {consoleHealth?.status ?? 'CHECKING'}
            </span>
          </dd>
        </div>
        <div><dt>Checks</dt><dd>{consoleHealth ? `${consoleHealth.fail} fail · ${consoleHealth.warn} warn · ${consoleHealth.unknown} unknown` : '—'}</dd></div>
      </dl>
      {consoleHealth ? (
        <ul className="ajm-api-list ajm-readiness">
          {consoleHealth.rows.map((row) => (
            <li key={row.id} data-console-check={row.id} data-console-row={row.status}>
              <code>{row.label}</code>
              <span>
                <strong className={`ajm-readiness__status ajm-readiness__status--${row.status.toLowerCase()}`}>{row.status}</strong>{' '}
                {row.detail}
                <em className="ajm-muted"> ({row.scope})</em>
                {row.fix ? <em className="ajm-muted"> Fix: {row.fix}</em> : null}
              </span>
            </li>
          ))}
        </ul>
      ) : <p className="ajm-muted">The console health report has not answered yet.</p>}
      <p className="ajm-muted">
        <code>UNKNOWN</code> means a check could not decide, so the endpoint reports it as degraded
        rather than healthy. Queue and readiness rows describe AEM&apos;s platform; console rows describe
        this bundle and its audit sinks.
      </p>
    </section>
  );
}

function QueueSection({ board }: Readonly<{ board: QueueBoard | undefined }>) {
  const stale = Boolean(board?.stale);
  const notes = board?.notes ?? [];
  const age = typeof board?.ageMs === 'number' && board.ageMs >= 0
    ? formatDuration(board.ageMs)
    : null;
  const staleAfter = typeof board?.staleAfterMs === 'number'
    ? formatDuration(board.staleAfterMs)
    : null;
  const lastKnown = board ? sloLabel(board.sloState) : '';
  const stateText = !board
    ? 'CHECKING'
    : stale
      ? (lastKnown === 'unknown' || lastKnown === 'no data'
        ? 'unknown'
        : `unknown (last known: ${lastKnown})`)
      : lastKnown;

  let emptyText: string | null = null;
  if (!board) emptyText = 'The queue board has not answered yet.';
  else if (!stale) emptyText = 'No queue has waiting work. That is NO_DATA for the SLO, not a pass.';

  return (
    <section className="ajm-panel" data-queue-slo-state={board?.sloState ?? 'LOADING'}>
      <h2>Queues and the wait SLO</h2>
      <dl className="ajm-kv">
        <div><dt>SLO</dt><dd>{board ? `created → started, ${formatDuration(board.sloMs)} per queue` : '—'}</dd></div>
        <div><dt>Board state</dt><dd data-queue-slo-state={board?.sloState ?? 'LOADING'}>{stateText}{stale ? ' · stale' : ''}</dd></div>
        {board ? (
          <div>
            <dt>Sample</dt>
            <dd>
              {age ?? 'unknown'} old{staleAfter ? ` · stale after ${staleAfter}` : ''}
              {board.sampleDurationMs === undefined ? '' : ` · sampled in ${formatDuration(board.sampleDurationMs)}`}
            </dd>
          </div>
        ) : null}
      </dl>
      {stale && board ? (
        <div className="ajm-banner ajm-banner--warning" role="status" data-queue-stale="true">
          <AlertTriangle size={16} />
          <div>
            <strong>The queue sample is stale (UNKNOWN), not an empty board.</strong>
            <span>
              {age ? `It is ${age} old` : 'Its age is unknown'}
              {staleAfter ? `, past the ${staleAfter} freshness window` : ', past the freshness window'}
              {', so queue rows may be missing or out of date.'}
            </span>
          </div>
        </div>
      ) : null}
      {board?.truncated ? (
        <div className="ajm-banner ajm-banner--warning" role="status" data-queue-truncated="true">
          <AlertTriangle size={16} />
          <div>
            <strong>The queue sample was truncated.</strong>
            <span>Some queues or topics are omitted at the sample cap.</span>
          </div>
        </div>
      ) : null}
      {notes.length > 0 ? (
        <ul className="ajm-api-list" data-queue-notes="true">
          {notes.map((note, index) => (
            <li key={`${index}-${note}`} className="ajm-muted">{note}</li>
          ))}
        </ul>
      ) : null}
      {board && board.queues.length > 0 ? (
        <ul className="ajm-api-list ajm-readiness">
          {board.queues.map((row) => (
            <li key={row.name} data-queue={row.name} data-queue-slo={row.slo.state}
              data-queue-stalled={row.stalled}>
              <code>{row.name}</code>
              <span>
                <strong className={`ajm-readiness__status ajm-readiness__status--${healthTone(row.slo.state)}`}>
                  {sloLabel(row.slo.state)}
                </strong>{' '}
                depth {row.depth} · p95 {formatDuration(row.waitP95Ms)} · oldest {formatDuration(row.oldestWaitMs)} ·{' '}
                {formatRate(row.completionPerMin)} completed · ETA {formatDrainEta(row.drainEtaSeconds, row.drainEtaCapped)}
                {row.stalled ? <strong className="ajm-muted"> · stalled: {row.stallDetail}</strong> : null}
                {' · '}burn 5m {formatRatio(row.slo.burnRate5m)}
              </span>
            </li>
          ))}
        </ul>
      ) : emptyText ? (
        <p className="ajm-muted">{emptyText}</p>
      ) : null}
      <p className="ajm-muted">
        Wait is measured from job creation to processing start for the jobs waiting now: exact for
        queued jobs, the served wait for active ones. Service time is the queue&apos;s average, not a
        percentile. Download the same board as <a href={`${resolveApiBase()}/queue.csv`}>CSV</a>.
      </p>
    </section>
  );
}

function diagnosticsFilename(report: Diagnostics): string {
  const stamp = `${report.instanceId}-${report.generatedAt}`.replace(/[^a-zA-Z0-9._-]+/g, '-');
  return `aem-job-manager-diagnostics-${stamp}.json`;
}

function DiagnosticsSection({
  diagnostics,
  onRun,
}: Readonly<{
  diagnostics: ReturnType<typeof useDiagnostics>;
  onRun: () => void;
}>) {
  const buttonLabel = diagnosticsButtonLabel(diagnostics.isFetching, Boolean(diagnostics.data));
  const report = diagnostics.data;
  const copyJson = async () => {
    if (!report) return;
    const copied = await copyText(JSON.stringify(report, null, 2));
    if (copied) {
      notifyToast('success', 'Diagnostics JSON copied');
    } else {
      notifyToast('error', 'Could not copy diagnostics JSON',
        'Clipboard access is unavailable; download the JSON instead.');
    }
  };
  const downloadJson = () => {
    if (!report) return;
    try {
      const blob = new Blob([JSON.stringify(report, null, 2)], { type: 'application/json' });
      const href = URL.createObjectURL(blob);
      const link = document.createElement('a');
      link.href = href;
      link.download = diagnosticsFilename(report);
      document.body.appendChild(link);
      link.click();
      link.remove();
      window.setTimeout(() => URL.revokeObjectURL(href), 1000);
      notifyToast('success', 'Diagnostics JSON downloaded');
    } catch (error) {
      notifyToast('error', 'Could not download diagnostics JSON',
        error instanceof Error ? error.message : undefined);
    }
  };
  return (
    <section className="ajm-panel">
      <h2>Diagnostics</h2>
      <p className="ajm-muted">
        Administrator only. The report names the service-user mapping, the audit path and the
        allowlisted effective settings; it never dumps OSGi configuration values and applies the
        same redaction as job detail.
      </p>
      <div className="ajm-access-actions">
        <button type="button" className="ajm-button ajm-button--secondary"
          onClick={onRun} disabled={diagnostics.isFetching}>
          {buttonLabel}
        </button>
        {report ? (
          <>
            <button type="button" className="ajm-button ajm-button--ghost" onClick={copyJson}>
              <Copy size={14} aria-hidden="true" /> Copy JSON
            </button>
            <button type="button" className="ajm-button ajm-button--ghost" onClick={downloadJson}>
              <Download size={14} aria-hidden="true" /> Download JSON
            </button>
          </>
        ) : null}
      </div>
      {diagnostics.error ? (
        <p className="ajm-inline-error" role="alert">{String(diagnostics.error.message)}</p>
      ) : null}
      {diagnostics.data ? (
        <div role="status" aria-live="polite" aria-atomic="true">
          <ul className="ajm-api-list ajm-readiness">
            {diagnostics.data.checks.map((check) => (
              <li key={check.id} data-diagnostics-check={check.id} data-diagnostics-row={check.status}>
                <code>{check.label}</code>
                <span>
                  <strong className={`ajm-readiness__status ajm-readiness__status--${healthTone(check.status)}`}>{check.status}</strong>{' '}
                  {check.detail}
                  {check.fix ? <em className="ajm-muted"> Fix: {check.fix}</em> : null}
                </span>
              </li>
            ))}
          </ul>
          <dl className="ajm-kv">
            <div><dt>Service user</dt><dd className="ajm-mono">{serviceUserLabel(diagnostics.data.serviceUser)}</dd></div>
            <div><dt>Audit probe</dt><dd>{diagnostics.data.audit.probe.status} · {auditProbeResidue(diagnostics.data.audit.probe)}</dd></div>
            <div><dt>Topic catalog</dt><dd>{diagnostics.data.topics.catalogSize}</dd></div>
            <div><dt>Emitted config keys</dt><dd className="ajm-mono">{diagnostics.data.settingsKeys.join(', ')}</dd></div>
          </dl>
        </div>
      ) : null}
    </section>
  );
}

function ConfigurationSection({ meta }: Readonly<{ meta: Meta }>) {
  let configurationMessage = (
    <p className="ajm-muted" data-selfservice-config="false">
      This instance&apos;s configuration and code are managed outside the console; the instance-admin links are hidden.
    </p>
  );
  if (meta.topology?.selfServiceConfig) {
    configurationMessage = (
      <p className="ajm-muted">All write actions are also controlled by OSGi kill switches, so a release freeze does not require a code change.</p>
    );
  } else if (probeUnknown(meta)) {
    configurationMessage = (
      <p className="ajm-muted" data-selfservice-config="unknown">
        The deployment profile could not be detected, so the instance-admin links are hidden until the
        probe can prove the platform. This is not the same as a managed platform; see the probe detail
        above.
      </p>
    );
  }

  const showLinks = isMutable(meta);
  return (
    <section className="ajm-panel">
      <h2>Configuration</h2>
      {configurationMessage}
      {showLinks ? (
        <ul className="ajm-links">
          {linkEnabled(meta, 'configMgr') ? (
            <li>
              <a href={linkHref(meta, 'configMgr', '/system/console/configMgr')} target="_blank" rel="noreferrer">
                Job Manager configuration <ExternalLink size={12} />
              </a>
            </li>
          ) : null}
          {linkEnabled(meta, 'osgiConsole') ? (
            <li>
              <a href={linkHref(meta, 'osgiConsole', '/system/console/bundles')} target="_blank" rel="noreferrer">
                OSGi bundle console <ExternalLink size={12} />
              </a>
            </li>
          ) : null}
          {linkEnabled(meta, 'crxDe') ? (
            <li>
              <a href={linkHref(meta, 'crxDe', '/crx/de/index.jsp')} target="_blank" rel="noreferrer">
                CRX/DE <ExternalLink size={12} />
              </a>
            </li>
          ) : null}
          {linkEnabled(meta, 'packageManager') ? (
            <li>
              <a href={linkHref(meta, 'packageManager', '/crx/packmgr/index.jsp')} target="_blank" rel="noreferrer">
                Package manager <ExternalLink size={12} />
              </a>
            </li>
          ) : null}
          {!linkEnabled(meta, 'configMgr') && linkReason(meta, 'configMgr')
            ? <li className="ajm-muted" data-link-hidden="true">{linkReason(meta, 'configMgr')}</li>
            : null}
        </ul>
      ) : null}
    </section>
  );
}

function environmentLabel(environment: Meta['environment']): string {
  const label = environment?.label?.trim();
  if (!label) return 'unconfigured';
  return environment?.unresolved ? 'unresolved' : label;
}

function environmentLabelSuffix(environment: Meta['environment']): string {
  if (environment?.unresolved) return ' · environment unresolved';
  const label = environment?.label?.trim();
  return label ? ` · ${label}` : '';
}

export function AboutView({ meta }: Readonly<{ meta: Meta }>) {
  // F1.8: the probe runs server-side; this is the only place an operator can see the answer.
  // F5.1: the same payload now carries the readiness doctor's rows.
  const health = useHealth();
  const queue = useQueue();
  const [diagnosticsRequested, setDiagnosticsRequested] = useState(false);
  const diagnostics = useDiagnostics(diagnosticsRequested && meta.capabilities.role === 'admin');
  const banner = environmentBanner(meta);
  const environmentSuffix = environmentLabelSuffix(meta.environment);
  return (
    <main className="ajm-main" id="ajm-main" tabIndex={-1}>
      <div className="ajm-page-heading">
        <div>
          <h1>About this console</h1>
          <p>
            Version {meta.version} · instance {meta.instanceId}
            {environmentSuffix} · signed in as {meta.user.id}
          </p>
        </div>
        <div className="ajm-page-heading__actions">
          <a className="ajm-button ajm-button--secondary" href="https://github.com/rohithv16/aem-job-manager" target="_blank" rel="noreferrer">
            Source
          </a>
          <a className="ajm-button ajm-button--secondary" href="https://github.com/rohithv16/aem-job-manager/tree/main/docs" target="_blank" rel="noreferrer">
            <BookOpen size={14} /> Documentation
          </a>
        </div>
      </div>

      {banner ? (
        <div className="ajm-banner ajm-banner--warning" role="status" aria-live="polite" data-environment-unresolved="true">
          <AlertTriangle size={16} />
          <div>
            <strong>The environment identity is unresolved.</strong>
            <span>{banner}</span>
          </div>
        </div>
      ) : null}

      <div className="ajm-about-grid">
        <section className="ajm-panel">
          <h2><ShieldCheck size={17} aria-hidden="true" /> Your access</h2>
          {/* Read-only summary: the full capabilities matrix (role, write mode, per-action grants,
              topic scope and elevation) has one detailed home on the Admin page. */}
          <dl className="ajm-kv">
            <div><dt>Role</dt><dd><span className={`ajm-role ajm-role--${meta.capabilities.role}`}>{meta.capabilities.role}</span></dd></div>
            <div><dt>Writes</dt><dd>{meta.capabilities.writable ? 'Allowed' : 'Not allowed'}</dd></div>
            <div><dt>Read audit</dt><dd>{yesNo(meta.capabilities.canViewAudit)}</dd></div>
            <div><dt>Read-only mode</dt><dd>{yesNo(meta.readOnlyMode)}</dd></div>
          </dl>
          <p className="ajm-muted">
            Roles come from the groups configured in <code>viewerGroups</code>,{' '}
            <code>operatorGroups</code> and <code>adminGroups</code>. The add-on creates no groups by
            default, and the built-in <code>admin</code> user is always an administrator. The Admin
            page lists every action this identity may take and the instance&apos;s elevation policy.
          </p>
        </section>

        <ReadinessSection meta={meta} report={health.data?.readiness} />


        <ConsoleHealthSection consoleHealth={health.data?.console} />

        <QueueSection board={queue.data} />

        {meta.capabilities.role === 'admin' ? (
          <DiagnosticsSection
            diagnostics={diagnostics}
            onRun={() => {
              if (diagnosticsRequested) void diagnostics.refetch();
              else setDiagnosticsRequested(true);
            }}
          />
        ) : null}

        <section className="ajm-panel">
          <h2>Query limits</h2>
          <dl className="ajm-kv">
            <div><dt>Default scope</dt><dd>{meta.defaults.scope}</dd></div>
            <div><dt>Default page size</dt><dd>{meta.defaults.limit}</dd></div>
            <div><dt>Maximum page size</dt><dd>{meta.limits.maxLimit}</dd></div>
            <div><dt>Maximum export</dt><dd>{meta.limits.maxExportRows}</dd></div>
            <div><dt>Instance modes</dt><dd className="ajm-mono">{meta.runModes || 'author'}</dd></div>
          </dl>
          <p className="ajm-muted">
            Query limits are enforced on the server. A filtered list is built from one bounded JobManager scan per
            query type, then filtered in memory; changing a status filter does not re-query the repository.
          </p>
        </section>

        <section className="ajm-panel">
          <h2>Edge protection</h2>
          <p className="ajm-muted">
            This console does not probe its own public URL: an Author JVM behind IMS, a VPN or egress
            rules cannot prove anything about the edge. Verify anonymity from outside AEM (a CI job, or a
            synthetic check curling the Dispatcher URL) and expect a login redirect or a
            401/403. A 2xx means the Dispatcher filters are serving the API to anonymous callers.
          </p>
        </section>

        <section className="ajm-panel">
          <h2>API surface</h2>
          <ul className="ajm-api-list">
            <li><code>GET …/jcr:content/api/meta.model.json</code><span>topics, capabilities, limits, topology, environment</span></li>
            <li><code>GET …/jcr:content/api/list.model.json</code><span>filtered list + summary + facets (Sling Models exporter)</span></li>
            <li><code>GET …/jcr:content/api/list.csv</code><span>the same view with owner, site and environment columns</span></li>
            <li><code>GET …/jcr:content/api/detail.model.json?id=</code><span>detail, phases, log, properties (Sling Models exporter)</span></li>
            <li><code>POST …/jcr:content/api/action</code><span>stop · retry · requeue · remove</span></li>
            <li><code>GET …/jcr:content/api/stats.model.json</code><span>overall counters and per-topic statistics</span></li>
            <li><code>GET …/jcr:content/api/audit.model.json</code><span>audit trail (CSV at <code>audit.csv</code>)</span></li>
            <li><code>GET …/jcr:content/api/health.model.json</code><span>readiness, deployment profile and bundle version</span></li>
          </ul>
        </section>

        <ConfigurationSection meta={meta} />
      </div>
    </main>
  );
}

function yesNo(value: boolean): string {
  return value ? 'Yes' : 'No';
}
