import type { ActionReason, Capabilities, Job, JobActionName } from '../api/types';

/**
 * The client half of the action-policy matrix (F1.2).
 *
 * The server sends `allowedActions` and `blockedReasons` per job; this module only renders them.
 * It never re-derives a rule, because a second copy of the rules is exactly what used to let the
 * console show a button the endpoint would refuse.
 */

/** SCHEDULE is deliberately not offered (#13): the console triggers jobs now via the dashboard. */
export const JOB_ACTIONS: JobActionName[] = ['STOP', 'RETRY', 'REQUEUE', 'REMOVE'];

export const ACTION_LABEL: Record<JobActionName, string> = {
  STOP: 'Stop',
  RETRY: 'Retry',
  REQUEUE: 'Requeue',
  REMOVE: 'Remove',
  SCHEDULE: 'Schedule',
};

/** Verb for "N of M selected can be <verb>". */
export const ACTION_VERB: Record<JobActionName, string> = {
  STOP: 'stopped',
  RETRY: 'retried',
  REQUEUE: 'requeued',
  REMOVE: 'removed',
  SCHEDULE: 'scheduled',
};

export const REASON_LABEL: Record<ActionReason, string> = {
  OK: 'Allowed',
  STATE_NOT_STOPPABLE: 'The job state does not allow this action',
  OOTB_PROTECTED: 'Out-of-the-box jobs are protected',
  READ_ONLY: 'The console is in read-only mode',
  ROLE_TOO_LOW: 'Your role is too low for this action',
  TERMINAL: 'The job has to finish first',
  RETRIES_EXHAUSTED: 'The retry budget is spent',
  UNKNOWN_STATE: 'The job state could not be read',
  ACTION_DISABLED: 'This console has the action switched off',
  RERUN_NOT_ALLOWED: 'The job already succeeded; re-runs are not enabled',
  QUEUE_SUSPENDED: 'The queue is suspended and is not processing now',
  NOT_FOUND: 'The job is no longer available',
  TOPIC_NOT_PERMITTED: 'Your team is not scoped to the topic of this job',
};

const CAPABILITY: Record<JobActionName, keyof Capabilities> = {
  STOP: 'canStop',
  RETRY: 'canRetry',
  REQUEUE: 'canRequeue',
  REMOVE: 'canRemove',
  SCHEDULE: 'canRequeue',
};

const LEGACY_FLAG: Record<JobActionName, 'stoppable' | 'retryable' | 'requeueable' | 'removable'> = {
  STOP: 'stoppable',
  RETRY: 'retryable',
  REQUEUE: 'requeueable',
  REMOVE: 'removable',
  SCHEDULE: 'requeueable',
};

/** The request-level gate: what the role and the freeze allow. */
export function capabilityAllows(action: JobActionName, capabilities: Capabilities): boolean {
  return Boolean(capabilities[CAPABILITY[action]]);
}

/**
 * The job-level verdict. `allowedActions` wins; the legacy boolean is only a fallback for a
 * payload produced before this field existed (a cached response, an older bundle).
 */
export function matrixAllows(job: Job, action: JobActionName): boolean {
  if (job.allowedActions) return job.allowedActions.includes(action);
  return Boolean(job[LEGACY_FLAG[action]]);
}

/** Both gates: the server's per-job matrix and the request-level capabilities. */
export function canAct(job: Job, action: JobActionName, capabilities: Capabilities): boolean {
  return capabilities.canView && matrixAllows(job, action) && capabilityAllows(action, capabilities);
}

/** Why an action is unavailable, honouring the read-only/role gate when the matrix allowed it. */
export function reasonFor(job: Job, action: JobActionName, capabilities: Capabilities): ActionReason | undefined {
  if (!capabilityAllows(action, capabilities)) {
    // `writable` is the effective mode (read-only OR a lifted elevation); fall back to the raw
    // switch when an older payload has no such field.
    const writable = capabilities.writable ?? !capabilities.readOnlyMode;
    return writable ? 'ROLE_TOO_LOW' : 'READ_ONLY';
  }
  return job.blockedReasons?.[action];
}

export function reasonLabel(reason?: ActionReason): string {
  return reason ? REASON_LABEL[reason] ?? reason : 'Not available';
}

/** Human sentence for a tooltip: "Stop blocked · the job has to finish first". */
export function blockedTitle(job: Job, action: JobActionName, capabilities: Capabilities): string {
  return `${ACTION_LABEL[action]} unavailable: ${reasonLabel(reasonFor(job, action, capabilities))}`;
}
