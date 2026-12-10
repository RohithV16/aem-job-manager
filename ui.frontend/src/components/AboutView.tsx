import { BookOpen, ExternalLink, Github, ShieldCheck } from 'lucide-react';
import type { Meta } from '../api/types';

export function AboutView({ meta }: { meta: Meta }) {
  return (
    <main className="ajm-main">
      <div className="ajm-page-heading">
        <div>
          <h1>About this console</h1>
          <p>Version {meta.version} · instance {meta.instanceId} · signed in as {meta.user.id}</p>
        </div>
        <div className="ajm-page-heading__actions">
          <a className="ajm-button ajm-button--secondary" href="https://github.com/rohithv16/aem-job-manager" target="_blank" rel="noreferrer">
            <Github size={14} /> Source
          </a>
          <a className="ajm-button ajm-button--secondary" href="https://github.com/rohithv16/aem-job-manager/tree/main/docs" target="_blank" rel="noreferrer">
            <BookOpen size={14} /> Documentation
          </a>
        </div>
      </div>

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
            Roles come from group membership: <code>aem-job-manager-viewers</code>, <code>aem-job-manager-operators</code>,
            <code>aem-job-manager-admins</code>. The built-in <code>administrators</code> group is always an administrator.
          </p>
        </section>

        <section className="ajm-panel">
          <h2>Query limits</h2>
          <dl className="ajm-kv">
            <div><dt>Default scope</dt><dd>{meta.defaults.scope}</dd></div>
            <div><dt>Default page size</dt><dd>{meta.defaults.limit}</dd></div>
            <div><dt>Maximum page size</dt><dd>{meta.limits.maxLimit}</dd></div>
            <div><dt>Maximum bulk action</dt><dd>{meta.limits.maxBulkActions}</dd></div>
            <div><dt>Maximum export</dt><dd>{meta.limits.maxExportRows}</dd></div>
            <div><dt>Instance modes</dt><dd className="ajm-mono">{meta.runModes || 'author'}</dd></div>
          </dl>
          <p className="ajm-muted">
            Query limits are enforced on the server. A filtered list is built from one bounded JobManager scan per
            query type, then filtered in memory; changing a status filter does not re-query the repository.
          </p>
        </section>

        <section className="ajm-panel">
          <h2>API surface</h2>
          <ul className="ajm-api-list">
            <li><code>GET /bin/aem-job-manager/meta</code><span>topics, vendors, capabilities, limits</span></li>
            <li><code>GET …/jcr:content/api/list.model.json</code><span>filtered list + summary + facets (Sling Models exporter)</span></li>
            <li><code>GET …/jcr:content/api/detail.model.json?id=</code><span>detail, phases, log, properties (Sling Models exporter)</span></li>
            <li><code>POST /bin/aem-job-manager/action</code><span>stop · retry · requeue · remove</span></li>
            <li><code>GET /bin/aem-job-manager/stats</code><span>overall, per-topic, trend history</span></li>
            <li><code>GET /bin/aem-job-manager/audit</code><span>audit trail (+ CSV export)</span></li>
            <li><code>GET /bin/aem-job-manager/vendors</code><span>vendor registry + OAG health</span></li>
            <li><code>GET /bin/aem-job-manager/health</code><span>readiness and bundle version</span></li>
          </ul>
        </section>

        <section className="ajm-panel">
          <h2>Configuration</h2>
          <p className="ajm-muted">All write actions are also controlled by OSGi kill switches, so a release freeze does not require a code change.</p>
          <ul className="ajm-links">
            <li>
              <a href="/system/console/configMgr/io.github.rohithv16.aem.jobmanager.config.JobManagerConfig" target="_blank" rel="noreferrer">
                Job Manager configuration <ExternalLink size={12} />
              </a>
            </li>
            <li>
              <a href="/system/console/configMgr/io.github.rohithv16.aem.jobmanager.config.VendorOagConfig" target="_blank" rel="noreferrer">
                Vendor / OAG factory configurations <ExternalLink size={12} />
              </a>
            </li>
            <li>
              <a href="/system/console/bundles" target="_blank" rel="noreferrer">
                OSGi bundle console <ExternalLink size={12} />
              </a>
            </li>
          </ul>
        </section>
      </div>
    </main>
  );
}

function yesNo(value: boolean): string {
  return value ? 'Allowed' : 'Not allowed';
}
