import { AlertTriangle, BookOpen, ExternalLink, ShieldCheck } from 'lucide-react';
import { useState } from 'react';
import { resolveApiBase } from '../api/client';
import type { Health, Meta, QueueBoard } from '../api/types';
import { useDiagnostics, useHealth, useQueue } from '../hooks';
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
        <div><dt>Environment</dt><dd className="ajm-mono">{meta.environment?.label || 'unconfigured'}</dd></div>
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
        The same checks run as the <code>AEM Job Manager readiness</code> Sling health check, so a broken
        group name or an unwritable audit path is a named FAIL row here instead of a 403 on the first write.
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
        <div><dt>Health-check tags</dt><dd className="ajm-mono">{consoleHealth?.tags?.join(', ') ?? 'aem-job-manager-console, aem-job-manager-platform'}</dd></div>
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
        These are the same rows the <code>AEM Job Manager console</code> and{' '}
        <code>AEM Job Manager platform</code> Sling health checks emit. <code>UNKNOWN</code> means the
        check could not decide, so it is reported as WARN to the platform and never as OK. Console rows
        can turn the check CRITICAL; queue and readiness rows can only warn, so a slow AEM is never
        mistaken for a broken console.
      </p>
    </section>
  );
}

function QueueSection({ board }: Readonly<{ board: QueueBoard | undefined }>) {
  return (
    <section className="ajm-panel" data-queue-slo-state={board?.sloState ?? 'LOADING'}>
      <h2>Queues and the wait SLO</h2>
      <dl className="ajm-kv">
        <div><dt>SLO</dt><dd>{board ? `created → started, ${formatDuration(board.sloMs)} per queue` : '—'}</dd></div>
        <div><dt>Board state</dt><dd data-queue-slo-state={board?.sloState ?? 'LOADING'}>{board ? sloLabel(board.sloState) : 'CHECKING'}</dd></div>
      </dl>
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
      ) : (
        <p className="ajm-muted">
          {board ? 'No queue has waiting work. That is NO_DATA for the SLO, not a pass.' : 'The queue board has not answered yet.'}
        </p>
      )}
      <p className="ajm-muted">
        Wait is measured from job creation to processing start for the jobs waiting now: exact for
        queued jobs, the served wait for active ones. Service time is the queue&apos;s average, not a
        percentile. Download the same board as <a href={`${resolveApiBase()}/queue.csv`}>CSV</a>.
      </p>
    </section>
  );
}

function DiagnosticsSection({
  diagnostics,
  onRun,
}: Readonly<{
  diagnostics: ReturnType<typeof useDiagnostics>;
  onRun: () => void;
}>) {
  const buttonLabel = diagnosticsButtonLabel(diagnostics.isFetching, Boolean(diagnostics.data));
  return (
    <section className="ajm-panel">
      <h2>Diagnostics</h2>
      <p className="ajm-muted">
        Administrator only. The report names the service-user mapping, the audit path and the
        allowlisted effective settings; it never dumps OSGi configuration values and applies the
        same redaction as job detail.
      </p>
      <button type="button" className="ajm-button ajm-button--secondary"
        onClick={onRun} disabled={diagnostics.isFetching}>
        {buttonLabel}
      </button>
      {diagnostics.error ? <p className="ajm-muted">{String(diagnostics.error.message)}</p> : null}
      {diagnostics.data ? (
        <>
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
            <div><dt>Service user</dt><dd className="ajm-mono">{diagnostics.data.serviceUser.resolvedUser ?? 'unresolved'} ({diagnostics.data.serviceUser.subservice})</dd></div>
            <div><dt>Audit probe</dt><dd>{diagnostics.data.audit.probe.status} · residue {String(diagnostics.data.audit.probe.residue)}</dd></div>
            <div><dt>Topic catalog</dt><dd>{diagnostics.data.topics.catalogSize}</dd></div>
            <div><dt>Emitted config keys</dt><dd className="ajm-mono">{diagnostics.data.settingsKeys.join(', ')}</dd></div>
          </dl>
        </>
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

function environmentLabelSuffix(label: string | null | undefined): string {
  if (label) return ` · ${label}`;
  return '';
}

export function AboutView({ meta }: Readonly<{ meta: Meta }>) {
  // F1.8: the probe runs server-side; this is the only place an operator can see the answer.
  // F5.1: the same payload now carries the readiness doctor's rows.
  const health = useHealth();
  const queue = useQueue();
  const [diagnosticsRequested, setDiagnosticsRequested] = useState(false);
  const diagnostics = useDiagnostics(diagnosticsRequested && meta.capabilities.role === 'admin');
  const banner = environmentBanner(meta);
  const environmentSuffix = environmentLabelSuffix(meta.environment?.label);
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
          <h2><ShieldCheck size={17} /> Your access</h2>
          <dl className="ajm-kv">
            <div><dt>Role</dt><dd><span className={`ajm-role ajm-role--${meta.capabilities.role}`}>{meta.capabilities.role}</span></dd></div>
            <div><dt>Stop jobs</dt><dd>{yesNo(meta.capabilities.canStop)}</dd></div>
            <div><dt>Retry jobs</dt><dd>{yesNo(meta.capabilities.canRetry)}</dd></div>
            <div><dt>Requeue jobs</dt><dd>{yesNo(meta.capabilities.canRequeue)}</dd></div>
            <div><dt>Remove history</dt><dd>{yesNo(meta.capabilities.canRemove)}</dd></div>
            <div><dt>Read audit</dt><dd>{yesNo(meta.capabilities.canViewAudit)}</dd></div>
            <div><dt>Purge audit</dt><dd>{yesNo(meta.capabilities.canPurgeAudit)}</dd></div>
            <div><dt>Read-only mode</dt><dd>{yesNo(meta.readOnlyMode)}</dd></div>
          </dl>
          <p className="ajm-muted">
            Roles come from group membership. The default groups are <code>aem-job-manager-viewers</code>,{' '}
            <code>aem-job-manager-operators</code> and <code>aem-job-manager-admins</code>, but the console
            reads whatever the OSGi configuration names, so a deployment can keep its own groups. Only the
            console admin group (and the local <code>admin</code> user) grants administrator rights; the
            platform <code>administrators</code> group does not.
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
            <li><code>GET …/jcr:content/api/stats.model.json</code><span>overall, per-topic, trend history</span></li>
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
  return value ? 'Allowed' : 'Not allowed';
}
