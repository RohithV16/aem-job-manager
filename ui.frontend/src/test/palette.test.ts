import { describe, expect, it } from 'vitest';
import type { Job } from '../api/types';
import { activeOptionId, jobEntries, nextOptionIndex, rankEntries, scoreEntry, scoreMatch } from '../lib/palette';

const entry = (label: string, extra: Partial<Parameters<typeof scoreEntry>[1]> = {}) => ({
  id: label,
  label,
  group: 'Test',
  kind: 'command' as const,
  run: () => undefined,
  ...extra,
});

describe('scored matching', () => {
  it('ranks exact, prefix, word prefix, substring and subsequence in that order', () => {
    const exact = scoreMatch('refresh', 'refresh');
    const prefix = scoreMatch('ref', 'refresh now');
    const word = scoreMatch('fail', "today's failures");
    const substring = scoreMatch('esh', 'refresh now');
    const subsequence = scoreMatch('rfr', 'refresh now');
    expect(exact).toBeGreaterThan(prefix);
    expect(prefix).toBeGreaterThan(word);
    expect(word).toBeGreaterThan(substring);
    expect(substring).toBeGreaterThan(subsequence);
    expect(subsequence).toBeGreaterThan(0);
  });

  it('returns nothing for letters that are not there, in order', () => {
    expect(scoreMatch('zzz', 'refresh now')).toBe(0);
    // 'f' then 'x' never appears in order.
    expect(scoreMatch('fx', 'refresh')).toBe(0);
    // …while a genuine subsequence does match.
    expect(scoreMatch('fresh', 'refresh')).toBeGreaterThan(0);
  });

  it('requires every token of a multi-word query', () => {
    expect(scoreEntry('fail today', entry("today's failures"))).toBeGreaterThan(0);
    expect(scoreEntry('fail yesterday', entry("today's failures"))).toBe(0);
  });

  it('scores the label above the keywords so commands beat ids', () => {
    const command = entry('View · Needs triage', { keywords: 'view needs-triage' });
    const job = entry('Import', { keywords: 'needs-triage-job-id' });
    const ranked = rankEntries([job, command], 'needs', 5);
    expect(ranked[0].entry.label).toBe('View · Needs triage');
  });
});

describe('ranking the palette', () => {
  const commands = [
    entry('View · Needs triage', { hint: 'Failures from the last 7 days', keywords: 'view needs-triage' }),
    entry('Refresh now', { keywords: 'reload' }),
    entry('Motion · off', { keywords: 'motion animation' }),
  ];
  const jobs = [
    { id: '2026/12/11/job-a', topic: 'com/acme/replication', topicLabel: 'Replication', state: 'FAILED', queue: 'main', progressStep: 0, progressSteps: 0, retryCount: 0, numberOfRetries: 0, terminal: true, stoppable: false, retryable: false, removable: false, requeueable: false, phases: [], slingState: 'ERROR' } as Job,
  ];

  it('keeps the caller order for an empty query', () => {
    const ranked = rankEntries([...commands, ...jobEntries(jobs, () => undefined)], '', 10);
    expect(ranked.map((row) => row.entry.label)).toEqual(['View · Needs triage', 'Refresh now', 'Motion · off', 'Replication']);
  });

  it('finds a job by id, topic or label', () => {
    const entries = jobEntries(jobs, () => undefined);
    expect(rankEntries(entries, 'replication', 5)[0].entry.id).toBe('job:2026/12/11/job-a');
    expect(rankEntries(entries, 'job-a', 5)[0].entry.id).toBe('job:2026/12/11/job-a');
    expect(rankEntries(entries, 'acme', 5)).toHaveLength(1);
  });

  it('caps the result list', () => {
    const many = Array.from({ length: 30 }, (_, index) => entry(`Command ${index}`, { keywords: 'command' }));
    expect(rankEntries(many, 'command', 8)).toHaveLength(8);
  });
});

describe('listbox index arithmetic', () => {
  it('wraps at both ends like a combo box', () => {
    expect(nextOptionIndex('ArrowDown', 0, 3)).toBe(1);
    expect(nextOptionIndex('ArrowDown', 2, 3)).toBe(0);
    expect(nextOptionIndex('ArrowUp', 0, 3)).toBe(2);
    expect(nextOptionIndex('Home', 2, 3)).toBe(0);
    expect(nextOptionIndex('End', 0, 3)).toBe(2);
    expect(nextOptionIndex('a', 0, 3)).toBeNull();
    expect(nextOptionIndex('ArrowDown', 0, 0)).toBeNull();
  });

  it('names the active option, clamped', () => {
    const ranked = rankEntries([entry('a'), entry('b')], '', 5);
    expect(activeOptionId(ranked, 1)).toBe('ajm-palette-option-1');
    expect(activeOptionId(ranked, 9)).toBe('ajm-palette-option-1');
    expect(activeOptionId([], 0)).toBeUndefined();
  });
});
