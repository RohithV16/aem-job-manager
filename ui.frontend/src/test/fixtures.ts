import type { Job } from '../api/types';

/**
 * Fixtures shared by the shell and page suites.
 *
 * Each suite used to carry its own copy of `capabilities` (identical in all four files) and of
 * `job()` (identical in two of them). Copies drift: a new required field on `Job` had to be added
 * in four places, and the analyser counted the same twenty lines four times.
 */

/** The administrator capability matrix every suite starts from. */
export const capabilities = {
  role: 'admin' as const, canView: true, canStop: true, canRetry: true, canRemove: true,
  canRequeue: true, canViewAudit: true, canPurgeAudit: true, readOnlyMode: false, writable: true,
};

/** A terminal failure with the actions an operator can take on it. */
export function job(index: number, over: Partial<Job> = {}): Job {
  return {
    id: `job-${index}`,
    topic: 'com/acme/payments/import',
    topicLabel: `Payments Import ${index}`,
    state: 'FAILED',
    slingState: 'ERROR',
    created: new Date(Date.now() - index * 60_000).toISOString(),
    progressStep: 1,
    progressSteps: 4,
    queue: 'payments',
    retryCount: 1,
    numberOfRetries: 3,
    terminal: true,
    stoppable: false,
    retryable: true,
    removable: true,
    requeueable: true,
    allowedActions: ['RETRY', 'REQUEUE', 'REMOVE'],
    blockedReasons: {},
    phases: [],
    ...over,
  };
}
