import { describe, expect, it } from 'vitest';
import type { Job, ListResponse, Pagination } from '../api/types';
import {
  anyCursorExpired,
  ariaRowCount,
  createNextPageGuard,
  flattenJobPages,
  jobsNewSinceStart,
  loadMoreLabel,
  nextToken,
  refetchLoadedPages,
  refetchSelectedPages,
  remainingAvailable,
} from '../lib/cursor';

function makeJob(id: string, created: string): Job {
  return {
    id,
    topic: 'com/acme/import',
    topicLabel: 'Import',
    state: 'FAILED',
    slingState: 'ERROR',
    created,
    progressStep: 0,
    progressSteps: 0,
    retryCount: 0,
    numberOfRetries: 0,
    terminal: true,
    allowedActions: [],
    blockedReasons: {},
    phases: [],
  } as Job;
}

function page(jobs: Job[], pagination: Partial<Pagination> = {}): ListResponse {
  return {
    jobs,
    summary: { total: jobs.length, active: 0, queued: 0, succeeded: 0, failed: jobs.length, stopped: 0 },
    topicGroups: {},
    topics: [],
    topicStatistics: [],
    pagination: {
      returned: jobs.length,
      available: 10,
      hasMore: true,
      truncated: false,
      generatedAt: '2026-12-11T10:00:00Z',
      nextCursorToken: null,
      cursorExpired: false,
      ...pagination,
    },
    warnings: [],
    partial: false,
    validStates: ['ACTIVE', 'QUEUED', 'FAILED', 'STOPPED', 'SUCCEEDED'],
    capabilities: {
      role: 'admin', canView: true, canStop: false, canRetry: false, canRemove: false,
      canRequeue: false, canViewAudit: true, canPurgeAudit: false, readOnlyMode: true, writable: false,
    },
    generatedAt: '2026-12-11T10:00:00Z',
  };
}

describe('paging with the keyset token', () => {
  const first = page([makeJob('a', '2026-12-11T09:00:00Z'), makeJob('b', '2026-12-11T08:00:00Z')], {
    nextCursorToken: 'tok-2',
  });
  const second = page([makeJob('c', '2026-12-11T07:00:00Z')], { nextCursorToken: null, hasMore: false });

  it('reads the keyset token', () => {
    expect(nextToken(first)).toBe('tok-2');
    expect(nextToken(page([], { nextCursorToken: null }))).toBeUndefined();
    expect(nextToken(second)).toBeUndefined();
  });

  it('flattens pages in load order', () => {
    const flat = flattenJobPages([first, second]);
    expect(flat.jobs.map((job) => job.id)).toEqual(['a', 'b', 'c']);
    expect(flat.received).toBe(3);
    expect(flat.duplicates).toBe(0);
  });

  it('drops a row a refreshed head page has already shown', () => {
    const refreshed = page([makeJob('a', '2026-12-11T09:00:00Z'), makeJob('b', '2026-12-11T08:00:00Z')]);
    const flat = flattenJobPages([refreshed, second]);
    expect(flat.jobs.map((job) => job.id)).toEqual(['a', 'b', 'c']);
    expect(flat.duplicates).toBe(0);
  });

  it('reports a refused cursor', () => {
    expect(anyCursorExpired([first, page([], { cursorExpired: true })])).toBe(true);
    expect(anyCursorExpired([first])).toBe(false);
  });
});

describe('new since you started', () => {
  const startedAt = Date.parse('2026-12-11T10:00:00Z');

  it('counts only jobs that are new to the baseline and created after the session opened', () => {
    const jobs = [
      makeJob('old', '2026-12-11T09:00:00Z'),
      makeJob('fresh', '2026-12-11T10:05:00Z'),
      makeJob('older-page', '2026-12-10T09:00:00Z'),
    ];
    const baseline = new Set(['old']);
    expect(jobsNewSinceStart(jobs, baseline, startedAt).map((job) => job.id)).toEqual(['fresh']);
  });

  it('counts nothing before a baseline exists', () => {
    expect(jobsNewSinceStart([makeJob('x', '2026-12-11T11:00:00Z')], null, startedAt)).toEqual([]);
  });
});

describe('load more labelling', () => {
  it('names the smaller of the page size and the remainder', () => {
    expect(remainingAvailable(900, 500)).toBe(400);
    expect(loadMoreLabel(500, 900, 500)).toBe('Load 400 more');
    expect(loadMoreLabel(500, 400, 200)).toBe('Load 200 more');
    expect(loadMoreLabel(500, 200, 200)).toBe('All jobs loaded');
  });
});

describe('H1 — one request per cursor', () => {
  it('lets exactly one same-tick caller through and frees the gate on release', () => {
    const guard = createNextPageGuard();
    expect(guard.fire(true)).toBe(true);
    // The sentinel and the button fire in the same tick: the second must be refused.
    expect(guard.fire(true)).toBe(false);
    expect(guard.inFlight).toBe(true);

    guard.release();
    expect(guard.inFlight).toBe(false);
    expect(guard.fire(true)).toBe(true);
  });

  it('refuses when the caller says there is nothing to load', () => {
    const guard = createNextPageGuard();
    expect(guard.fire(false)).toBe(false);
    expect(guard.inFlight).toBe(false);
    // A refused request must not leave the gate closed for the next real one.
    expect(guard.fire(true)).toBe(true);
  });
});

describe('H3 — a poll refreshes every held page', () => {
  it('re-walks page 0 then each held cursor, in order, and reflects a page-2 state change', async () => {
    const seen: (string | undefined)[] = [];
    const result = await refetchLoadedPages([undefined, 'tok-2'], async (cursor, index) => {
      seen.push(cursor);
      if (index === 0) {
        return page([makeJob('a', '2026-12-11T09:00:00Z')], { nextCursorToken: 'tok-2', generatedAt: '2026-12-11T10:00:05Z' });
      }
      // Page 2's job has since failed; the old head-only poll left this row rendering SUCCEEDED.
      const changed = { ...makeJob('c', '2026-12-11T07:00:00Z'), state: 'FAILED' as const };
      return page([changed], { hasMore: false, generatedAt: '2026-12-11T10:00:05Z' });
    });

    expect(seen).toEqual([undefined, 'tok-2']);
    expect(result.expired).toBe(false);
    expect(result.pages).toHaveLength(2);
    const flat = flattenJobPages(result.pages);
    expect(flat.jobs.map((job) => job.id)).toEqual(['a', 'c']);
    expect(flat.jobs[1].state).toBe('FAILED');
  });

  it('drops back to page one when a held cursor expired', async () => {
    const result = await refetchLoadedPages([undefined, 'tok-2'], async (_cursor, index) =>
      index === 0
        ? page([makeJob('a', '2026-12-11T09:00:00Z')], { nextCursorToken: 'tok-2' })
        : page([], { cursorExpired: true, hasMore: false }),
    );
    expect(result.expired).toBe(true);
    expect(result.pages).toHaveLength(1);
    expect(result.pages[0].jobs.map((job) => job.id)).toEqual(['a']);
  });

  it('keeps the fresh head page when page 0 itself reports an expired cursor', async () => {
    const fresh = page([makeJob('a', '2026-12-11T09:00:00Z')], { cursorExpired: true });
    const loaded = await refetchLoadedPages([undefined], async () => fresh);
    expect(loaded.expired).toBe(true);
    expect(loaded.pages).toEqual([fresh]);
    const selected = await refetchSelectedPages([undefined], [page([])], async () => fresh, [0]);
    expect(selected.expired).toBe(true);
    expect(selected.pages).toEqual([fresh]);
  });
});

describe('H2 — aria-rowcount arithmetic', () => {
  it('counts the header and never falls below the rendered rows', () => {
    expect(ariaRowCount(42, 3)).toBe(43);
    expect(ariaRowCount(1, 3)).toBe(4);
    expect(ariaRowCount(undefined, 3)).toBe(4);
    // The last data row's index is rendered + 1 and is always within the count.
    expect(3 + 1).toBeLessThanOrEqual(ariaRowCount(1, 3));
  });
});
