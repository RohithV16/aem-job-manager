import type { JobQueryParams } from '../api/client';
import type { Filters } from './urlState';

/**
 * The one mapping from a `Filters` object to the request the list endpoint receives.
 *
 * It lives here, not inside `JobsPage`, so a saved view's round trip can be asserted against the
 * request the component actually sends. A test that re-implemented this mapping would prove only
 * that the test agrees with itself.
 *
 * Dimensions the endpoint cannot filter on (`owner`, `slaOnly`, `site`) are round-tripped in stored
 * filters and saved views for compatibility; no UI control currently applies them.
 */
export const DEFAULT_PAGE_LIMIT = 50;

export function jobQueryFor(filters: Filters, maxLimit: number): JobQueryParams {
  return {
    scope: filters.scope,
    topics: filters.topics,
    // Raw states (GIVEN_UP/DROPPED) travel as `state` too: the server splits them into its
    // rawStates filter, so one parameter list carries both halves of the FAILED family.
    states: [...filters.states, ...filters.rawStates],
    q: filters.q || undefined,
    // An absolute window wins; otherwise the relative range travels unresolved and `fetchJobs`
    // turns it into `from` on every request (see JobQueryParams.range).
    from: filters.from || undefined,
    to: filters.to || undefined,
    range: filters.from ? undefined : filters.range,
    limit: Math.min(DEFAULT_PAGE_LIMIT, maxLimit),
    sort: filters.sort,
    order: filters.order,
    group: filters.group === 'fingerprint' ? 'fingerprint' : undefined,
  };
}
