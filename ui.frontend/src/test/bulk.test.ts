import { describe, expect, it } from 'vitest';
import type { BulkStatus } from '../api/types';
import { bulkPollIsTerminal, isTerminalBulk, mergeBulkStatus } from '../lib/bulk';

/**
 * T10.6 — the background batch's own rules, separated from the component that polls it.
 *
 * Three decisions the console used to get wrong in one inline `.catch`: what ends a batch, which
 * failures are worth another poll, and whether an answer that arrives after the operator cancelled
 * may still be applied.
 */

function batch(status: BulkStatus['status'], over: Partial<BulkStatus> = {}): BulkStatus {
  return {
    id: 'batch-1', action: 'RETRY', status, total: 40, processed: 10,
    applied: 10, skipped: 0, failed: 0, createdBy: 'admin', createdAt: 1, finishedAt: null,
    message: null, ...over,
  };
}

describe('a batch’s terminal states', () => {
  it('treats DONE, CANCELLED, FAILED and ABANDONED as finished, and nothing else', () => {
    expect(isTerminalBulk('DONE')).toBe(true);
    expect(isTerminalBulk('CANCELLED')).toBe(true);
    expect(isTerminalBulk('FAILED')).toBe(true);
    expect(isTerminalBulk('ABANDONED')).toBe(true);
    expect(isTerminalBulk('QUEUED')).toBe(false);
    expect(isTerminalBulk('RUNNING')).toBe(false);
  });
});

describe('which poll failures end the polling', () => {
  it('stops only when the record is gone', () => {
    expect(bulkPollIsTerminal({ status: 404 })).toBe(true);
  });

  it('keeps polling through a transient failure, because the batch keeps running', () => {
    expect(bulkPollIsTerminal({ status: 500 })).toBe(false);
    expect(bulkPollIsTerminal({ status: 503 })).toBe(false);
    expect(bulkPollIsTerminal(new Error('Failed to fetch'))).toBe(false);
    expect(bulkPollIsTerminal(null)).toBe(false);
    expect(bulkPollIsTerminal(undefined)).toBe(false);
    expect(bulkPollIsTerminal('404')).toBe(false);
  });
});

describe('applying a polled answer', () => {
  it('applies a fresh answer for the batch on screen', () => {
    const current = batch('RUNNING', { processed: 10 });
    const next = batch('RUNNING', { processed: 20 });

    expect(mergeBulkStatus(current, next, 3, 3)).toBe(next);
  });

  it('ignores an answer that was in flight when the operator cancelled', () => {
    const cancelled = batch('CANCELLED', { processed: 10, message: 'Cancelled after 10 jobs.' });
    const stale = batch('RUNNING', { processed: 20 });

    // The request was sent at epoch 3; the cancel moved the batch on to epoch 4.
    expect(mergeBulkStatus(cancelled, stale, 3, 4)).toBe(cancelled);
  });

  it('never applies an answer for another batch', () => {
    const current = batch('RUNNING');
    const other = batch('DONE', { id: 'batch-2' });

    expect(mergeBulkStatus(current, other, 1, 1)).toBe(current);
  });
});
