import { ExternalLink, RefreshCw, ShieldAlert, ShieldCheck } from 'lucide-react';
import type { Meta, Vendor } from '../api/types';
import { useVendorHealth, useVendors } from '../hooks';
import { EmptyState } from './EmptyState';

const GRID = 'minmax(180px, 1.4fr) 110px minmax(180px, 1.2fr) minmax(200px, 1.6fr) 120px 90px 140px 52px';

export function VendorsView({ meta }: { meta: Meta }) {
  const vendors = useVendors();

  return (
    <main className="ajm-main">
      <div className="ajm-page-heading">
        <div>
          <h1>Vendors &amp; OAG</h1>
          <p>
            Vendor topic mappings, ownership and outbound API gateway health. Credentials are read from
            Cloud Manager environment variables and are never returned by the API.
          </p>
        </div>
        <div className="ajm-page-heading__actions">
          <button type="button" className="ajm-button ajm-button--secondary" onClick={() => vendors.refetch()} disabled={vendors.isFetching}>
            <RefreshCw size={14} className={vendors.isFetching ? 'ajm-spin' : undefined} /> Refresh
          </button>
          <a className="ajm-button ajm-button--primary" href="/system/console/configMgr/io.github.rohithv16.aem.jobmanager.config.VendorOagConfig" target="_blank" rel="noreferrer">
            <ExternalLink size={14} /> Add vendor
          </a>
        </div>
      </div>

      {!meta.capabilities.canViewVendors ? (
        <EmptyState icon={<ShieldAlert size={28} />} title="Vendors are not available for your role" />
      ) : vendors.error ? (
        <div className="ajm-banner ajm-banner--error" role="alert">
          <strong>Unable to load vendors.</strong>
          <span>{vendors.error.message}</span>
        </div>
      ) : vendors.data?.vendors.length ? (
        <div className="ajm-table ajm-table--vendors" role="table" aria-rowcount={vendors.data.vendors.length}>
          <div className="ajm-table__header" role="row" style={{ gridTemplateColumns: GRID }}>
            <div role="columnheader">Vendor</div>
            <div role="columnheader">Status</div>
            <div role="columnheader">OAG endpoint</div>
            <div role="columnheader">Topics</div>
            <div role="columnheader">Owner</div>
            <div role="columnheader">SLA</div>
            <div role="columnheader">Credentials</div>
            <div role="columnheader" aria-label="Actions" />
          </div>
          <div className="ajm-table__scroll ajm-table__scroll--audit">
            {vendors.data.vendors.map((vendor) => <VendorRow key={vendor.id} vendor={vendor} />)}
          </div>
        </div>
      ) : (
        <EmptyState
          title="No vendor configurations"
          message="Create a VendorOagConfig factory configuration to map vendor topics and gateway endpoints."
        />
      )}
    </main>
  );
}

function VendorRow({ vendor }: { vendor: Vendor }) {
  const health = useVendorHealth(vendor.id, vendor.oagEnabled && vendor.enabled);
  const status = String(health.data?.status ?? (vendor.oagEnabled ? 'UNKNOWN' : 'DISABLED'));
  return (
    <div className="ajm-table__row ajm-table__row--static ajm-table__row--vendor" role="row" style={{ gridTemplateColumns: GRID }}>
      <div role="cell" className="ajm-table__topic">
        <strong>{vendor.name}</strong>
        <span className="ajm-mono">{vendor.id}</span>
      </div>
      <div role="cell">
        <span className={`ajm-health ajm-health--${status.toLowerCase()}`}>
          {status === 'UP' ? <ShieldCheck size={13} /> : <ShieldAlert size={13} />}
          {status}
        </span>
      </div>
      <div role="cell" className="ajm-mono ajm-cell-clip" title={vendor.oagBaseUrl}>
        {vendor.oagBaseUrl ? `${vendor.oagBaseUrl}${vendor.oagHealthPath ?? ''}` : '—'}
      </div>
      <div role="cell" className="ajm-vendor-topics ajm-vendor-topics--cell">
        {vendor.topicPatterns.length ? vendor.topicPatterns.map((pattern) => (
          <code key={pattern}>{pattern}</code>
        )) : <span className="ajm-muted">No topics mapped</span>}
      </div>
      <div role="cell">
        <span>{vendor.owner || '—'}</span>
        {vendor.contact ? <span className="ajm-cell-sub">{vendor.contact}</span> : null}
      </div>
      <div role="cell" className="ajm-mono">{vendor.slaMinutes > 0 ? `${vendor.slaMinutes} min` : '—'}</div>
      <div role="cell">
        {vendor.oagEnabled ? (
          <span className={`ajm-credential ${vendor.credentialsConfigured ? 'ajm-credential--ok' : 'ajm-credential--missing'}`}>
            {vendor.credentialsConfigured ? 'Configured' : 'Missing'}
          </span>
        ) : (
          <span className="ajm-muted">Not configured</span>
        )}
      </div>
      <div role="cell" className="ajm-table__actions">
        <a
          className="ajm-icon-button"
          href={`/system/console/configMgr/io.github.rohithv16.aem.jobmanager.config.VendorOagConfig~${encodeURIComponent(vendor.id)}`}
          target="_blank"
          rel="noreferrer"
          title="Edit vendor configuration"
          aria-label={`Edit ${vendor.name}`}
        >
          <ExternalLink size={14} />
        </a>
      </div>
    </div>
  );
}
