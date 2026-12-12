import { describe, expect, it } from 'vitest';
import { jobQueryString } from '../api/client';
import { JOB_ACTIONS, ACTION_LABEL, reasonLabel } from '../lib/actions';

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
  it('offers schedule alongside the four immediate actions', () => {
    expect(JOB_ACTIONS).toContain('SCHEDULE');
    expect(ACTION_LABEL.SCHEDULE).toBe('Schedule');
  });

  it('explains the phase 2 refusal codes', () => {
    expect(reasonLabel('RERUN_NOT_ALLOWED')).toMatch(/already succeeded/i);
    expect(reasonLabel('QUEUE_SUSPENDED')).toMatch(/suspended/i);
    expect(reasonLabel('QUEUE_SUSPENDED')).not.toMatch(/broken/i);
  });
});
