import { useState } from 'react';
import { AlertTriangle, Download, ExternalLink, RefreshCw } from 'lucide-react';
import type { Health, Meta, TopologyLink } from '../api/types';
import { attestationCsvUrl, downloadCsv } from '../api/client';
import { useHealth } from '../hooks';
import { notifyToast } from '../lib/toastStore';
import { formatTime } from '../lib/format';
import type { ViewDef } from '../lib/views';
import { ViewBar } from './ViewBar';

/**
 * The destinations the server may report (F24).
 *
 * In the server's order an operator looks for them, each with the name the product actually goes
 * by and a line saying what it is for. The keys are the ones `DeploymentProfileService` emits
 * (`osgiConsole`, `configMgr`, `crxDe`, `packageManager`); the old code unfurled an unknown key by
 * splitting its camelCase, which printed "Osgi Console" and "Crx De" — four equal, unexplained
 * links that looked like a machine's guesses rather than a product's names.
 */
interface ToolInfo {
  label: string;
  purpose: string;
}

const TOOLS: Record<string, ToolInfo> = {
  osgiConsole: { label: 'OSGi Console', purpose: 'bundle and configuration state' },
  configMgr: { label: 'Configuration Manager', purpose: 'this console’s own OSGi settings' },
  crxDe: { label: 'CRX DE', purpose: 'inspect repository content' },
  packageManager: { label: 'Package Manager', purpose: 'install and inspect content packages' },
  systemConsole: { label: 'System Console', purpose: 'every platform console in one page' },
  jmx: { label: 'JMX', purpose: 'runtime metrics and operations' },
};

/** The server's own order, and a stable tail for a key this release does not know. */
const TOOL_ORDER = Object.keys(TOOLS);
const UNKNOWN_TOOL_PURPOSE = 'reported by this instance';

/** A key with no entry is shown as the server spelled it, never as a guess at a product name. */
function toolInfo(key: string): ToolInfo {
  return TOOLS[key] ?? { label: key, purpose: UNKNOWN_TOOL_PURPOSE };
}

function toolRank(key: string): number {
  const index = TOOL_ORDER.indexOf(key);
  return index === -1 ? TOOL_ORDER.length : index;
}

/**
 * One destination: its name, the one line saying what it is for, and — when it is off — why (F24).
 * The purpose is part of the link's text, so four links are four explained destinations rather than
 * four bare nouns an operator has to have memorised.
 */
function safeToolHref(href: string | null | undefined): string | undefined {
  if (!href) return undefined;
  const trimmed = href.trim();
  if (trimmed.startsWith('/') && !trimmed.startsWith('//')) return trimmed;
  try {
    const parsed = new URL(trimmed);
    return parsed.protocol === 'http:' || parsed.protocol === 'https:' ? trimmed : undefined;
  } catch {
    return undefined;
  }
}

function ToolLink({ toolKey, link }: Readonly<{ toolKey: string; link: TopologyLink }>) {
  const info = toolInfo(toolKey);
  const href = safeToolHref(link.href);
  return (
    <li className="ajm-admin__tool" data-tool={toolKey}>
      {link.enabled && href ? (
        <a className="ajm-admin__tool-link" href={href} target="_blank" rel="noreferrer">
          <ExternalLink size={13} aria-hidden="true" />{' '}
          <strong className="ajm-admin__tool-name">{info.label}</strong>{' '}
          <span className="ajm-admin__tool-purpose">{info.purpose}</span>
        </a>
      ) : (
        <span className="ajm-admin__tool-off" title={link.reason ?? undefined}>
          <strong className="ajm-admin__tool-name">{info.label}</strong>{' '}
          <span className="ajm-admin__tool-purpose">{info.purpose}</span>{' '}
          <em className="ajm-admin__tool-reason">{link.reason || 'not available on this instance'}</em>
        </span>
      )}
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
export interface AdminSavedViews {
  views: ViewDef[];
  activeId?: string | null;
  canSave: boolean;
  currentUserId?: string | null;
  onApply: (view: ViewDef) => void;
  onSave: (name: string) => string | undefined | Promise<string | undefined>;
  onEdit: (
    id: string,
    name: string,
    replaceFilters: boolean,
  ) => string | undefined | Promise<string | undefined>;
  onDelete: (id: string) => void | Promise<void>;
}

function profileTierSuffix(topology: NonNullable<Meta['topology']>): string {
  if (topology.publish) return ' · publish tier';
  if (topology.author) return ' · author tier';
  return '';
}

function platformSuffix(topology: NonNullable<Meta['topology']>): string {
  if (topology.cloud) return ' · Cloud';
  if (topology.sdk) return ' · SDK';
  return '';
}

function environmentText(environment: Meta['environment']): string {
  if (environment?.unresolved) {
    const detail = environment.detail ? ` · ${environment.detail}` : '';
    return `environment unresolved${detail}`;
  }
  if (environment?.configured) return environment.label;
  return 'not configured';
}

function tierSuffix(tier: string): string {
  if (tier === 'publish') return ' · read-only';
  return '';
}

function writesText(meta: Meta): string {
  if (meta.capabilities.writable) {
    if (meta.capabilities.readOnlyMode) return 'on (elevated)';
    return 'on';
  }
  if (meta.capabilities.readOnlyMode) return 'off (read-only mode)';
  return 'off (no write capability)';
}

function topicScopeText(meta: Meta): string {
  if (meta.capabilities.topicPrefixes == null) return 'all topics';
  if (meta.capabilities.topicPrefixes.length === 0) return 'none — no topic is in scope';
  return meta.capabilities.topicPrefixes.join(' · ');
}

function elevationText(meta: Meta): string {
  if (!meta.elevation) {
    return 'Elevation is available to administrators. A grant applies to your user only, never to the whole instance.';
  }
  let text = 'Elevation is available';
  if (meta.elevation.maxMinutes) text += ` for up to ${meta.elevation.maxMinutes} minutes`;
  if (meta.elevation.active && meta.elevation.expiresAt) {
    text += ` — your grant is active until ${formatTime(meta.elevation.expiresAt)}`;
  } else {
    text += ' — you have no grant right now';
  }
  return `${text}. A grant applies to your user only, never to the whole instance.`;
}

function optionalAlertText(value: boolean | undefined): string {
  if (value === undefined) return '—';
  if (value) return 'on';
  return 'off';
}

function successDigestText(relay: NonNullable<Meta['relay']>): string {
  if (relay.notifySuccesses === undefined) return '—';
  let text = relay.notifySuccesses ? 'on' : 'off';
  if (relay.successCron) text += ` · ${relay.successCron}`;
  if (relay.successCronValid === false) text += ' (cron invalid)';
  return text;
}

function warningSuffix(count: number): string {
  if (!count) return '';
  if (count === 1) return ` · ${count} warning`;
  return ` · ${count} warnings`;
}

function InstanceFacts({
  meta,
  topology,
  environment,
}: Readonly<{
  meta: Meta;
  topology: NonNullable<Meta['topology']>;
  environment: Meta['environment'];
}>) {
  return (
    <article className="ajm-panel">
      <h2>Instance</h2>
      <dl className="ajm-admin__facts">
        <dt>Instance id</dt>
        <dd className="ajm-mono">{meta.instanceId || 'not stitched'}</dd>
        <dt>Version</dt>
        <dd>{meta.version}</dd>
        <dt>Profile</dt>
        <dd>
          {topology.profile}
          {profileTierSuffix(topology)}
          {platformSuffix(topology)}
        </dd>
        <dt>Run modes</dt>
        <dd className="ajm-mono">{meta.runModes || '—'}</dd>
        <dt>Environment</dt>
        <dd
          data-environment={environment?.configured ? environment.label : undefined}
          data-environment-unresolved={environment?.unresolved ? 'true' : undefined}
        >
          {environmentText(environment)}
        </dd>
        <dt>Tier</dt>
        <dd data-tier={topology.tier}>
          {topology.tier}
          {tierSuffix(topology.tier)}
        </dd>
        <dt>Meta generated</dt>
        <dd>{formatTime(meta.generatedAt)}</dd>
      </dl>
    </article>
  );
}

function AccessFacts({ meta }: Readonly<{ meta: Meta }>) {
  const [exporting, setExporting] = useState(false);

  const exportAttestation = async () => {
    setExporting(true);
    try {
      await downloadCsv(attestationCsvUrl(), 'access-attestation.csv');
      notifyToast('success', 'Access attestation exported');
    } catch (error) {
      notifyToast('error', 'Access attestation export failed',
        error instanceof Error ? error.message : undefined);
    } finally {
      setExporting(false);
    }
  };

  return (
    <article className="ajm-panel">
      <h2>Your access</h2>
      <dl className="ajm-admin__facts">
        <dt>Identity</dt>
        <dd className="ajm-mono">{meta.user.id}</dd>
        <dt>Role</dt>
        <dd>
          <span className={`ajm-role ajm-role--${meta.capabilities.role}`}>{meta.capabilities.role}</span>
        </dd>
        <dt>Writes</dt>
        <dd>{writesText(meta)}</dd>
        <dt>May stop · retry · remove · requeue</dt>
        <dd className="ajm-admin__caps">
          {([
            ['canStop', 'stop'],
            ['canRetry', 'retry'],
            ['canRemove', 'remove'],
            ['canRequeue', 'requeue'],
          ] as const).map(([key, label], index) => {
            const allowed = Boolean(meta.capabilities[key]);
            return (
              <span key={key} className="ajm-admin__cap">
                {index > 0 ? <span aria-hidden="true"> · </span> : null}
                {label}{' '}
                <span aria-hidden="true">{allowed ? '✓' : '✗'}</span>
                <span className="ajm-sr-only">{allowed ? ' allowed' : ' not allowed'}</span>
              </span>
            );
          })}
        </dd>
        <dt>Topic scope</dt>
        <dd className="ajm-mono">{topicScopeText(meta)}</dd>
        <dt>Audit</dt>
        <dd>{meta.capabilities.canViewAudit ? 'read' : 'no read'}</dd>
      </dl>
      {meta.capabilities.role === 'admin' ? (
        <p>
          <button
            type="button"
            className="ajm-button ajm-button--ghost"
            onClick={exportAttestation}
            disabled={exporting}
          >
            <Download size={14} aria-hidden="true" />
            {exporting ? 'Preparing access attestation…' : 'Export access attestation CSV'}
          </button>
        </p>
      ) : null}
      <p className="ajm-muted">{elevationText(meta)}</p>
    </article>
  );
}

function NotificationsSection({ relay }: Readonly<{ relay: Meta['relay'] }>) {
  if (!relay) {
    return (
      <section className="ajm-panel" aria-label="Notifications">
        <h2>Notifications</h2>
        <p className="ajm-muted">Notification status was not reported by this instance.</p>
      </section>
    );
  }

  const relayState = relay.enabled ? 'on' : 'off';
  const slackState = relay.slack ? 'configured' : 'not configured';
  const teamsState = relay.teams ? 'configured' : 'not configured';
  const emailState = relay.email ? 'configured' : 'not configured';

  return (
    <section className="ajm-panel" aria-label="Notifications">
      <h2>Notifications</h2>
      <dl className="ajm-admin__facts">
        <dt>Relay</dt>
        <dd>{relayState}</dd>
        <dt>Slack</dt>
        <dd>{slackState}</dd>
        <dt>Teams</dt>
        <dd>{teamsState}</dd>
        <dt>Email</dt>
        <dd>{emailState}</dd>
        <dt>Failure alerts</dt>
        <dd>{optionalAlertText(relay.notifyFailures)}</dd>
        <dt>Operation alerts</dt>
        <dd>{optionalAlertText(relay.notifyOperations)}</dd>
        <dt>Success digest</dt>
        <dd>{successDigestText(relay)}</dd>
        {relay.lastOutcome ? (
          <>
            <dt>Last delivery outcome</dt>
            <dd>{relay.lastOutcome}</dd>
          </>
        ) : null}
        {relay.lastError ? (
          <>
            <dt>Last error</dt>
            <dd>{relay.lastError}</dd>
          </>
        ) : null}
        {relay.lastErrorAt ? (
          <>
            <dt>Last error at</dt>
            <dd>{formatTime(relay.lastErrorAt)}</dd>
          </>
        ) : null}
        {relay.posted !== undefined ? (
          <>
            <dt>Posted / refused / failed</dt>
            <dd>{relay.posted} / {relay.refused ?? 0} / {relay.failed ?? 0}</dd>
          </>
        ) : null}
        {relay.sentSlack !== undefined ? (
          <>
            <dt>Sent (Slack / Teams / Email)</dt>
            <dd>{relay.sentSlack ?? 0} / {relay.sentTeams ?? 0} / {relay.sentEmail ?? 0}</dd>
          </>
        ) : null}
        {relay.remaining !== undefined ? (
          <>
            <dt>Send cap remaining</dt>
            <dd>
              {relay.remaining} of {relay.cap ?? '—'}
              {relay.failureRemaining !== undefined ? ` · failures ${relay.failureRemaining}` : ''}
              {relay.queued !== undefined ? ` · queued ${relay.queued}` : ''}
            </dd>
          </>
        ) : null}
      </dl>
      <p className="ajm-muted">
        Counts are per instance since it started; they reset on restart and are not cluster
        totals. No webhook URLs or recipients are shown here.
      </p>
    </section>
  );
}

function failingSuffix(count: number): string {
  if (!count) return '';
  return ` · ${count} failing`;
}

function ReadinessSection({
  readiness,
  health,
}: Readonly<{
  readiness: Health['readiness'];
  health: ReturnType<typeof useHealth>;
}>) {
  return (
    <section className="ajm-panel" aria-label="Readiness">
      <h2>
        Readiness{' '}
        {readiness ? (
          <span className={`ajm-badge ajm-badge--${readiness.status.toLowerCase()}`}>
            {readiness.status}
            {failingSuffix(readiness.fail)}
            {warningSuffix(readiness.warn)}
          </span>
        ) : null}
      </h2>
      {health.isLoading ? <p className="ajm-muted">Running the doctor…</p> : null}
      {health.error ? (
        <div className="ajm-banner ajm-banner--error" role="alert">
          <AlertTriangle size={16} aria-hidden="true" />
          <div>
            <strong>The health probe failed:</strong> <span>{health.error.message}</span>
          </div>
          <button
            type="button"
            className="ajm-button ajm-button--ghost"
            onClick={() => health.refetch()}
            disabled={health.isFetching}
          >
            <RefreshCw size={14} aria-hidden="true" /> Retry
          </button>
        </div>
      ) : null}
      {/* Summary only: the full doctor and console-health rows live on About. */}
      <p className="ajm-muted">The detailed readiness and console-health checks are listed on the About page.</p>
    </section>
  );
}

function ToolsSection({
  links,
}: Readonly<{ links: NonNullable<Meta['topology']>['links'] }>) {
  return (
    <section className="ajm-panel" aria-label="Tools">
      <h2>AEM tools</h2>
      <ul className="ajm-admin__tools">
        {Object.keys(links)
          .sort((a, b) => toolRank(a) - toolRank(b) || a.localeCompare(b))
          .map((key) => <ToolLink key={key} toolKey={key} link={links[key]} />)}
      </ul>
      {Object.keys(links).length === 0 ? (
        <p className="ajm-muted">This instance did not report any tool links.</p>
      ) : null}
    </section>
  );
}

function LimitsSection({ limits }: Readonly<{ limits: Meta['limits'] }>) {
  return (
    <section className="ajm-panel" aria-label="Limits">
      <h2>Limits</h2>
      <dl className="ajm-admin__facts ajm-admin__facts--wide">
        <dt>Page size cap</dt>
        <dd>{limits.maxLimit} jobs</dd>
        <dt>Export cap</dt>
        <dd>{limits.maxExportRows} rows</dd>
        <dt>Reason</dt>
        <dd>at least {limits.minReasonLength} characters on a write</dd>
        <dt>Audit retention</dt>
        <dd>{limits.auditRetentionDays} days</dd>
      </dl>
    </section>
  );
}

export function AdminView({ meta, savedViews }: Readonly<{ meta: Meta; savedViews?: AdminSavedViews }>) {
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
        <InstanceFacts meta={meta} topology={topology} environment={environment} />

        <AccessFacts meta={meta} />
      </section>

      <NotificationsSection relay={meta.relay} />

      {savedViews ? (
        <section className="ajm-panel" aria-label="Saved views">
          <h2>Saved views</h2>
          <p className="ajm-hint">
            {savedViews.canSave
              ? 'Create, apply, edit or remove filter views for the jobs list.'
              : 'Apply any saved view; creating, editing or removing one needs an administrator with writes enabled.'}{' '}
            Views saved here are shared with everyone who can use this console.
          </p>
          <div className="ajm-admin__views">
            <ViewBar
              views={savedViews.views}
              activeId={savedViews.activeId ?? null}
              canSave={savedViews.canSave}
              currentUserId={savedViews.currentUserId}
              isAdmin
              variant="panel"
              onApply={savedViews.onApply}
              onSave={savedViews.onSave}
              onEdit={savedViews.onEdit}
              onDelete={savedViews.onDelete}
            />
          </div>
        </section>
      ) : null}

      <ReadinessSection readiness={readiness} health={health} />
      <ToolsSection links={topology.links} />
      <LimitsSection limits={limits} />
    </main>
  );
}

/** Meta may omit topology; health may still carry one. */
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
