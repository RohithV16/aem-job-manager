import { RefreshCw, RotateCcw, Square, Trash2 } from 'lucide-react';
import type { LucideIcon } from 'lucide-react';
import type { ActionReason, Capabilities, Job, JobActionName } from '../api/types';

/**
 * The client half of the action-policy matrix (F1.2).
 *
 * The server sends `allowedActions` and `blockedReasons` per job; this module only renders them.
 * It never re-derives a rule, because a second copy of the rules is exactly what used to let the
 * console show a button the endpoint would refuse.
 */

export const JOB_ACTIONS: JobActionName[] = ['STOP', 'RETRY', 'REQUEUE', 'REMOVE'];

export const ACTION_LABEL: Record<JobActionName, string> = {
  STOP: 'Stop',
  RETRY: 'Retry',
  REQUEUE: 'Requeue',
  REMOVE: 'Remove',
};

/** Verb for "N of M selected can be <verb>". */
export const ACTION_VERB: Record<JobActionName, string> = {
  STOP: 'stopped',
  RETRY: 'retried',
  REQUEUE: 'requeued',
  REMOVE: 'removed',
};

/**
 * The one action presentation registry. Table buttons, the detail bar, the confirm plan and the
 * palette read their icon and wording from here so the same verb cannot wear two glyphs or two
 * labels on different surfaces. Retry and Requeue are separate icons: they do different things.
 */
export const ACTION_ICON: Record<JobActionName, LucideIcon> = {
  STOP: Square,
  RETRY: RotateCcw,
  REQUEUE: RefreshCw,
  REMOVE: Trash2,
};

export const ACTION_TONE: Record<JobActionName, 'danger' | 'primary'> = {
  STOP: 'danger',
  RETRY: 'primary',
  REQUEUE: 'primary',
  REMOVE: 'danger',
};

/** The confirmation sentence for one action, with the job's visible topic label filled in. */
export const ACTION_DESCRIPTION: Record<JobActionName, (topicLabel: string) => string> = {
  STOP: (topic) => `Stop “${topic}”? Active work may be interrupted. The action is recorded in the audit trail.`,
  RETRY: (topic) => `Queue “${topic}” for another attempt using the same properties?`,
  REQUEUE: (topic) => `Create a new job from “${topic}” with the same properties?`,
  REMOVE: (topic) => `Remove “${topic}” from the job history? This does not undo side effects.`,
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
};

/** The request-level gate: what the role and the freeze allow. */
export function capabilityAllows(action: JobActionName, capabilities: Capabilities): boolean {
  return Boolean(capabilities[CAPABILITY[action]]);
}

/** The job-level verdict from the server's action-policy matrix. */
export function matrixAllows(job: Job, action: JobActionName): boolean {
  return job.allowedActions.includes(action);
}

/** Both gates: the server's per-job matrix and the request-level capabilities. */
export function canAct(job: Job, action: JobActionName, capabilities: Capabilities): boolean {
  return capabilities.canView && matrixAllows(job, action) && capabilityAllows(action, capabilities);
}

/** Why an action is unavailable, honouring the read-only/role gate when the matrix allowed it. */
export function reasonFor(job: Job, action: JobActionName, capabilities: Capabilities): ActionReason | undefined {
  if (!capabilityAllows(action, capabilities)) {
    return capabilities.writable ? 'ROLE_TOO_LOW' : 'READ_ONLY';
  }
  return job.blockedReasons[action];
}

export function reasonLabel(reason?: ActionReason): string {
  return reason ? REASON_LABEL[reason] ?? reason : 'Not available';
}

/** Human sentence for a tooltip: "Stop blocked · the job has to finish first". */
export function blockedTitle(job: Job, action: JobActionName, capabilities: Capabilities): string {
  return `${ACTION_LABEL[action]} unavailable: ${reasonLabel(reasonFor(job, action, capabilities))}`;
}
