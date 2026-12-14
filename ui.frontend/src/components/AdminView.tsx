import { AlertTriangle, CheckCircle2, ExternalLink, MinusCircle, XCircle } from 'lucide-react';
import type { Meta, ReadinessCheck } from '../api/types';
import { useHealth } from '../hooks';
import { formatTime } from '../lib/format';

/** Tool keys the server may expose, in the order an operator looks for them. */
const TOOL_ORDER = ['osgi', 'configManager', 'crxde', 'packageManager', 'systemConsole', 'jmx'];
const TOOL_LABEL: Record<string, string> = {
  osgi: 'OSGi console (bundles)',
  configManager: 'OSGi configuration manager',
  crxde: 'CRX/DE Lite',
  packageManager: 'Package manager',
  systemConsole: 'System console',
  jmx: 'JMX / operations',
};

function toolLabel(key: string): string {
  return TOOL_LABEL[key] ?? key.replace(/([A-Z])/g, ' $1').replace(/^./, (letter) => letter.toUpperCase());
}

const STATUS_ICON = {
  PASS: CheckCircle2,
  WARN: AlertTriangle,
  FAIL: XCircle,
  SKIP: MinusCircle,
} as const;

function ReadinessRow({ row }: { row: ReadinessCheck }) {
  const Icon = STATUS_ICON[row.status] ?? MinusCircle;
  return (
    <li className={`ajm-admin__check ajm-admin__check--${row.status.toLowerCase()}`}>
      <Icon size={15} aria-hidden="true" />
      <div>
        <strong>
          {row.label} <span className="ajm-sr-only">({row.status.toLowerCase()})</span>
        </strong>
        <span>{row.detail}</span>
        {row.fix ? <code className="ajm-admin__fix">{row.fix}</code> : null}
      </div>
    </li>
  );
}

/**
 * Admin: the instance's own facts, in one place, all read-only.
 *
 * This is the page an operator opens when the answer is "is the console installed correctly?"
 * rather than "what is the queue doing?" — the tier and profile the deployment resolved to, the
 * access this identity actually has, the readiness doctor's rows, and the AEM tools this instance
 * offers. Nothing here writes; the actions that do live on the jobs they apply to.
 */
export function AdminView({ meta }: { meta: Meta }) {
  const health = useHealth();
  const readiness = health.data?.readiness;
  const topology = topologyOf(meta, health.data?.topology);
  const environment = meta.environment ?? health.data?.environment;
  const limits = meta.limits;

  return (
    <main className="ajm-main" id="ajm-main" tabIndex={-1}>
      <div className="ajm-page-heading">
        <div>
          <h1>Admin</h1>
          <p>
            How this console is installed, what this identity may do, and which AEM tools the
            instance offers.
          </p>
        </div>
      </div>

      <section className="ajm-admin__grid" aria-label="Instance and access">
        <article className="ajm-card">
          <h2>Instance</h2>
          <dl className="ajm-admin__facts">
            <dt>Instance id</dt>
            <dd className="ajm-mono">{meta.instanceId || 'not stitched'}</dd>
            <dt>Version</dt>
            <dd>{meta.version}</dd>
            <dt>Profile</dt>
            <dd>
              {topology.profile}
              {topology.publish ? ' · publish tier' : topology.author ? ' · author tier' : ''}
              {topology.cloud ? ' · Cloud' : topology.sdk ? ' · SDK' : ''}
            </dd>
            <dt>Run modes</dt>
            <dd className="ajm-mono">{meta.runModes || '—'}</dd>
            <dt>Environment</dt>
            <dd
              data-environment={environment?.configured ? environment.label || environment.id : undefined}
              data-environment-unresolved={environment?.unresolved ? 'true' : undefined}
            >
              {environment?.unresolved
                ? `environment unresolved${environment.detail ? ` · ${environment.detail}` : ''}`
                : environment?.configured
                  ? `${environment.label || environment.id}${environment.region ? ` · ${environment.region}` : ''}`
                  : 'not configured'}
            </dd>
            <dt>Tier</dt>
            <dd data-tier={topology.tier}>
              {topology.tier}
              {topology.tier === 'publish' ? ' · read-only' : ''}
            </dd>
            <dt>Meta generated</dt>
            <dd>{formatTime(meta.generatedAt)}</dd>
          </dl>
        </article>

        <article className="ajm-card">
          <h2>Your access</h2>
          <dl className="ajm-admin__facts">
            <dt>Identity</dt>
            <dd className="ajm-mono">{meta.user.id}</dd>
            <dt>Role</dt>
            <dd>
              <span className={`ajm-role ajm-role--${meta.capabilities.role}`}>{meta.capabilities.role}</span>
            </dd>
            <dt>Writes</dt>
            <dd>
              {meta.capabilities.writable
                ? meta.capabilities.readOnlyMode
                  ? 'on (elevated)'
                  : 'on'
                : meta.capabilities.readOnlyMode
                  ? 'off (read-only mode)'
                  : 'off (no write capability)'}
            </dd>
            <dt>May stop · retry · remove · requeue</dt>
            <dd>
              {['canStop', 'canRetry', 'canRemove', 'canRequeue']
                .map((key) => `${key.replace('can', '').toLowerCase()} ${meta.capabilities[key as keyof typeof meta.capabilities] ? '✓' : '✗'}`)
                .join(' · ')}
            </dd>
            <dt>Topic scope</dt>
            <dd className="ajm-mono">
              {meta.capabilities.topicPrefixes == null
                ? 'all topics'
                : meta.capabilities.topicPrefixes.length === 0
                  ? 'none — no topic is in scope'
                  : meta.capabilities.topicPrefixes.join(' · ')}
            </dd>
            <dt>Audit</dt>
            <dd>
              {meta.capabilities.canViewAudit ? 'read' : 'no read'}
              {meta.capabilities.canPurgeAudit ? ' · purge' : ''}
            </dd>
          </dl>
          {meta.elevation?.allowElevation ? (
            <p className="ajm-muted">
              Elevation is available{meta.elevation.maxMinutes ? ` for up to ${meta.elevation.maxMinutes} minutes` : ''}
              {meta.elevation.active && meta.elevation.expiresAt
                ? ` — your grant is active until ${formatTime(meta.elevation.expiresAt)}`
                : ' — you have no grant right now'}
              . A grant applies to your user only, never to the whole instance.
            </p>
          ) : (
            <p className="ajm-muted">Elevation is disabled on this instance; writes require a writable role.</p>
          )}
        </article>
      </section>

      <section className="ajm-card" aria-label="Readiness">
        <h2>
          Readiness{' '}
          {readiness ? (
            <span className={`ajm-badge ajm-badge--${readiness.status.toLowerCase()}`}>
              {readiness.status}
              {readiness.fail ? ` · ${readiness.fail} failing` : ''}
              {readiness.warn ? ` · ${readiness.warn} warning${readiness.warn === 1 ? '' : 's'}` : ''}
            </span>
          ) : null}
        </h2>
        {health.isLoading ? <p className="ajm-muted">Running the doctor…</p> : null}
        {health.error ? (
          <p className="ajm-banner ajm-banner--error" role="alert">
            The health probe failed: {health.error.message}
          </p>
        ) : null}
        {readiness ? (
          <ul className="ajm-admin__checks">
            {readiness.checks.map((row) => <ReadinessRow key={row.id} row={row} />)}
          </ul>
        ) : null}
      </section>

      <section className="ajm-card" aria-label="Tools">
        <h2>AEM tools</h2>
        <ul className="ajm-admin__tools">
          {Object.keys(topology.links).sort((a, b) => {
            const order = TOOL_ORDER.indexOf(a) - TOOL_ORDER.indexOf(b);
            return order !== 0 ? order : a.localeCompare(b);
          }).map((key) => {
            const link = topology.links[key];
            return (
              <li key={key}>
                {link.enabled && link.href ? (
                  <a href={link.href} target="_blank" rel="noreferrer">
                    <ExternalLink size={13} aria-hidden="true" /> {toolLabel(key)}
                  </a>
                ) : (
                  <span className="ajm-muted" title={link.reason ?? undefined}>
                    {toolLabel(key)} — {link.reason || 'not available on this instance'}
                  </span>
                )}
              </li>
            );
          })}
        </ul>
        {Object.keys(topology.links).length === 0 ? (
          <p className="ajm-muted">This instance did not report any tool links.</p>
        ) : null}
      </section>

      <section className="ajm-card" aria-label="Limits">
        <h2>Limits</h2>
        <dl className="ajm-admin__facts ajm-admin__facts--wide">
          <dt>Page size cap</dt>
          <dd>{limits.maxLimit} jobs</dd>
          <dt>Bulk action cap</dt>
          <dd>{limits.maxBulkActions} jobs per request</dd>
          <dt>Export cap</dt>
          <dd>{limits.maxExportRows} rows</dd>
          <dt>Reason</dt>
          <dd>at least {limits.minReasonLength} characters on a write</dd>
          <dt>Audit retention</dt>
          <dd>{limits.auditRetentionDays} days</dd>
        </dl>
      </section>
    </main>
  );
}

/** Older servers ship meta without topology; health may still carry one. */
function topologyOf(meta: Meta, fromHealth: Meta['topology']) {
  return meta.topology ?? fromHealth ?? {
    profile: 'unknown',
    tier: 'unknown',
    mutableApps: false,
    selfServiceConfig: false,
    installPermitted: false,
    packageManager: false,
    cloud: false,
    sdk: false,
    author: false,
    publish: false,
    probeFailed: false,
    detail: '',
    links: {},
  };
}
