import type { Job, ListResponse } from '../api/types';

/**
 * Cursor pagination (F3.3).
 *
 * The server pages with an opaque keyset token (`nextCursorToken`), not an
 * offset. This module flattens the pages the infinite query holds, merges a
 * refreshed first page back in without disturbing the pages below it, and
 * counts jobs that arrived *after* the operator opened the list.
 *
 * Everything here is pure so the paging contract is tested without a network.
 */

export interface FlattenedJobs {
  jobs: Job[];
  /** Rows received across all pages, including duplicates dropped by the merge. */
  received: number;
  /** Rows dropped because a later-loaded page repeated an id. */
  duplicates: number;
}

/**
 * Flatten pages in load order, dropping an id that a refresh of page 0 has
 * already shown. The first occurrence wins: it comes from the freshest page.
 */
export function flattenJobPages(pages: readonly ListResponse[]): FlattenedJobs {
  const seen = new Set<string>();
  const jobs: Job[] = [];
  let received = 0;
  for (const page of pages) {
    for (const job of page.jobs) {
      received += 1;
      if (seen.has(job.id)) continue;
      seen.add(job.id);
      jobs.push(job);
    }
  }
  return { jobs, received, duplicates: received - jobs.length };
}

/* ── H3: polling must not leave pages 2..n frozen ─────────────────────────── */

export interface RefreshedPages {
  /** The reloaded pages, in order. Empty pages are still returned so page params line up. */
  pages: ListResponse[];
  pageParams: (string | undefined)[];
  /** True when the server refused a held cursor; `pages` then holds the head page only. */
  expired: boolean;
}

/**
 * Re-walk every loaded page, in order, using the cursors the query already holds.
 *
 * <p>A poll used to refresh page 0 and splice it over the older pages. That kept the tail frozen:
 * a job that changed state on page 2 kept rendering its old state, and a new row could break the
 * header's sort order at the page-0 boundary with nothing disclosed. The cursors are held, so the
 * honest thing is to spend the requests: page 0 first, then each held cursor in order.</p>
 *
 * <p>If a cursor has expired, the whole chain is unusable and the caller must drop back to page 1
 * — the result reports {@code expired} and only the head page.</p>
 */
export async function refetchLoadedPages(
  pageParams: readonly (string | undefined)[],
  fetchPage: (cursor: string | undefined, index: number) => Promise<ListResponse>,
): Promise<RefreshedPages> {
  const pages: ListResponse[] = [];
  const kept: (string | undefined)[] = [];
  for (let index = 0; index < pageParams.length; index += 1) {
    const page = await fetchPage(pageParams[index], index);
    if (page.pagination?.cursorExpired) {
      if (index === 0) {
        // The fresh head page itself is still the most honest answer available.
        return { pages: [page], pageParams: [pageParams[0]], expired: true };
      }
      // A later page refused its cursor: keep only the head, which is honest on its own.
      return { pages: pages.slice(0, 1), pageParams: kept.slice(0, 1), expired: true };
    }
    pages.push(page);
    kept.push(pageParams[index]);
  }
  return { pages, pageParams: kept, expired: false };
}

/**
 * Refresh a bounded set of held pages, leaving the others exactly as they were.
 *
 * <p>A poll used to re-walk every loaded page. With eight pages open that was eight sequential
 * requests every five seconds — a self-inflicted burst that grew with how far the operator
 * scrolled. The head is refreshed on every tick (it carries the summary and the sort boundary) and
 * one deeper page is refreshed per tick, round-robin, so the whole chain converges within
 * {@code pageCount} ticks while each tick costs at most two requests.</p>
 *
 * <p>Same refusal contract as {@link #refetchLoadedPages}: a page whose cursor the server refused
 * means the chain is unusable, so only the head is kept and {@code expired} is reported.</p>
 */
export async function refetchSelectedPages(
  pageParams: readonly (string | undefined)[],
  previous: readonly ListResponse[],
  fetchPage: (cursor: string | undefined, index: number) => Promise<ListResponse>,
  indices: readonly number[],
): Promise<RefreshedPages> {
  const pages = [...previous];
  const kept = [...pageParams];
  for (const index of indices) {
    if (index < 0 || index >= previous.length || index >= pageParams.length) continue;
    const page = await fetchPage(pageParams[index], index);
    if (page.pagination?.cursorExpired) {
      if (index === 0) {
        return { pages: [page], pageParams: [pageParams[0]], expired: true };
      }
      return { pages: pages.slice(0, 1), pageParams: kept.slice(0, 1), expired: true };
    }
    pages[index] = page;
  }
  return { pages, pageParams: kept, expired: false };
}

/* ── H1: one request per cursor, however many triggers fire in a tick ─────── */

export interface NextPageGuard {
  readonly inFlight: boolean;
  /**
   * Ask for the next page. Returns false when a request is already in flight (the sentinel and
   * the button raced) or when the caller says there is nothing to load. The guard is synchronous,
   * so two callers in the same tick cannot both pass it.
   */
  fire: (canRequest: boolean) => boolean;
  /** Called by the request's own settlement; never by a caller. */
  release: () => void;
}

/**
 * The in-flight gate shared by the sentinel and the explicit "Load more" button.
 *
 * <p>Both used to read the render-time {@code isFetchingNextPage}, so a click in the same tick as
 * an IntersectionObserver callback issued two requests for the same cursor.</p>
 */
export function createNextPageGuard(): NextPageGuard {
  let inFlight = false;
  return {
    get inFlight() {
      return inFlight;
    },
    fire(canRequest: boolean) {
      if (inFlight || !canRequest) return false;
      inFlight = true;
      return true;
    },
    release() {
      inFlight = false;
    },
  };
}

/** True when the server rejected the cursor the client sent. */
export function anyCursorExpired(pages: readonly ListResponse[]): boolean {
  return pages.some((page) => page.pagination.cursorExpired === true);
}

/** The next page token, or undefined when the server has handed out everything. */
export function nextToken(page: ListResponse | undefined): string | undefined {
  const token = page?.pagination.nextCursorToken;
  return token?.length ? token : undefined;
}

/**
 * `aria-rowcount` for the job table (H2).
 *
 * The header row is row 1 (`aria-rowindex=1`), so the count includes it. The server total can be
 * *smaller* than the rows on screen after a poll shrinks the window while pages 1..n are still
 * held, so the rendered count is the floor: the last row's index is always <= the declared count.
 */
export function ariaRowCount(available: number | undefined, rendered: number): number {
  return Math.max(available ?? 0, rendered) + 1;
}

/**
 * Jobs that appeared after the operator started looking: not in the baseline
 * snapshot of page 0, and created after the session opened. Rows that arrive
 * from older pages are therefore never counted as "new".
 */
export function jobsNewSinceStart(
  jobs: readonly Job[],
  baseline: ReadonlySet<string> | null,
  startedAt: number,
): Job[] {
  if (!baseline) return [];
  return jobs.filter((job) => {
    if (baseline.has(job.id)) return false;
    if (!job.created) return false;
    const created = Date.parse(job.created);
    return !Number.isNaN(created) && created >= startedAt;
  });
}

/** How many more rows the server says exist beyond what is loaded. */
export function remainingAvailable(available: number, loaded: number): number {
  return Math.max(0, available - loaded);
}

/**
 * The label for the explicit load-more control. It names the page size so the
 * operator knows what the click costs, and the remainder when that is smaller.
 */
export function loadMoreLabel(pageSize: number, available: number, loaded: number): string {
  const left = remainingAvailable(available, loaded);
  if (left === 0) return 'All jobs loaded';
  return `Load ${Math.min(pageSize, left)} more`;
}
