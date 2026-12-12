import type { Meta, ReadinessReport } from '../api/types';

/**
 * F5.2: read the topology descriptor, never guess it.
 *
 * The SPA used to offer "open OSGi console" and "CRX/DE" to every instance. On AEM as a Cloud
 * Service those links 403, and a link that fails is worse than no link: it teaches the operator
 * that the console is broken rather than that the platform is managed. `linkEnabled` is the one
 * predicate every such link is rendered from.
 */
export function linkEnabled(meta: Meta | undefined, key: string): boolean {
  return Boolean(meta?.topology?.links?.[key]?.enabled);
}

/** Why a link is hidden, for the tooltip/copy that replaces it. */
export function linkReason(meta: Meta | undefined, key: string): string | null {
  return meta?.topology?.links?.[key]?.reason ?? null;
}

/**
 * The descriptor is the single source for a link's target, not just its visibility, so the SPA
 * never hardcodes a console path the server did not offer (L2). The fallback is for an older
 * server that returned `enabled` without `href`.
 */
export function linkHref(meta: Meta | undefined, key: string, fallback: string): string {
  const href = meta?.topology?.links?.[key]?.href;
  return href && href.length > 0 ? href : fallback;
}

/**
 * True when a failed probe is the reason no links are offered. Distinct from `isMutable` so the
 * About copy can say "could not be detected" instead of "managed outside the console" (L1).
 */
export function probeUnknown(meta: Meta | undefined): boolean {
  const topology = meta?.topology;
  if (!topology) return false;
  return Boolean(topology.probeFailed) || topology.profile === 'unknown';
}

/** True when the instance is known to be mutable enough for instance-admin links. */
export function isMutable(meta: Meta | undefined): boolean {
  return Boolean(meta?.topology?.mutableApps);
}

/** The profile name to show, or "detecting" when an older server returned no descriptor. */
export function profileLabel(meta: Meta | undefined): string {
  const profile = meta?.topology?.profile;
  if (!profile) return 'detecting';
  return profile === 'aemaacs' ? 'AEMaaCS' : profile.toUpperCase();
}

/**
 * F5.3: a banner is due while an environment placeholder is still literal. An unconfigured
 * environment is a hint, not an error, so it does not raise the banner.
 */
export function environmentBanner(meta: Meta | undefined): string | null {
  const environment = meta?.environment;
  if (!environment?.unresolved) return null;
  return environment.detail
    || 'An environment placeholder was not substituted; the console is not labelled with a real environment.';
}

/** The worst status wins; an older server without a report is "unknown", never PASS. */
export function readinessTone(report: ReadinessReport | undefined): 'pass' | 'warn' | 'fail' | 'unknown' {
  if (!report) return 'unknown';
  if (report.fail > 0) return 'fail';
  if (report.warn > 0) return 'warn';
  return 'pass';
}
