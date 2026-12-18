import { describe, expect, it } from 'vitest';
import { jobQueryString } from '../api/client';
import { JOB_ACTIONS, ACTION_LABEL, blockedTitle, matrixAllows, reasonLabel } from '../lib/actions';
import type { Job } from '../api/types';

/**
 * Phase 2 client contracts: the query string carries the keyset cursor and the grouping selectors,
 * and the new policy reason codes have operator-facing wording.
 */
describe('jobQueryString', () => {
  it('passes the opaque cursor through unchanged', () => {
    const query = jobQueryString({ cursor: 'eyJ2IjoyfQ', limit: 50 });
    expect(query).toContain('cursor=eyJ2IjoyfQ');
    expect(query).not.toContain('cursor=0');
  });

  it('carries group and fingerprint', () => {
    const query = jobQueryString({ group: 'fingerprint', fingerprint: 'abc123def456' });
    expect(query).toContain('group=fingerprint');
    expect(query).toContain('fingerprint=abc123def456');
  });
});

describe('actions', () => {
  it('offers the four immediate actions and no scheduling control', () => {
    // #13: scheduling was removed from the console; jobs are triggered now from the Trigger page.
    expect(JOB_ACTIONS).toEqual(['STOP', 'RETRY', 'REQUEUE', 'REMOVE']);
    expect(JOB_ACTIONS).not.toContain('SCHEDULE');
    expect(ACTION_LABEL.STOP).toBe('Stop');
  });

  it('explains the phase 2 refusal codes', () => {
    expect(reasonLabel('RERUN_NOT_ALLOWED')).toMatch(/already succeeded/i);
    expect(reasonLabel('QUEUE_SUSPENDED')).toMatch(/suspended/i);
    expect(reasonLabel('QUEUE_SUSPENDED')).not.toMatch(/broken/i);
  });

  it('falls back to the legacy per-action flag when allowedActions is absent', () => {
    const legacy = { retryable: true, stoppable: false } as Job;
    expect(matrixAllows(legacy, 'RETRY')).toBe(true);
    expect(matrixAllows(legacy, 'STOP')).toBe(false);
    expect(matrixAllows({ ...legacy, allowedActions: ['STOP'] } as Job, 'RETRY')).toBe(false);
  });

  it('builds a tooltip naming the refused verb and its reason', () => {
    const job = { allowedActions: [], blockedReasons: {} } as unknown as Job;
    const caps = {
      role: 'operator', canView: true, canStop: false, canRetry: false, canRemove: false,
      canRequeue: false, canViewAudit: false, canPurgeAudit: false, readOnlyMode: false, writable: true,
    } as const;
    expect(blockedTitle(job, 'STOP', { ...caps })).toContain('Stop unavailable');
    expect(blockedTitle(job, 'STOP', { ...caps })).toContain('role is too low');
  });
});
