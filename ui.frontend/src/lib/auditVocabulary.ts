/**
 * Human vocabulary and tone maps for values that arrive from the audit/action APIs.
 *
 * The wire sends Sling/audit enums (`STOP_REQUESTED`, `CANCELLED_OTHER`, `INTENT`, …). They are
 * identifiers, not operator language; rendering them raw turned a compliance surface into a
 * decoder exercise. This is the one place filters, rows, pills and toast details look them up.
 * Unknown future codes fall back to a readable title-cased form rather than disappearing.
 */
export type AuditTone = 'success' | 'warning' | 'danger' | 'neutral' | 'accent';

export const AUDIT_ACTIONS = [
  'ALL', 'LIST', 'VIEW', 'EXPORT', 'STOP', 'RETRY', 'REMOVE', 'REQUEUE', 'PURGE', 'ELEVATION',
] as const;

export const AUDIT_ACTION_LABEL: Record<string, string> = {
  ALL: 'All actions',
  LIST: 'List jobs',
  VIEW: 'View job',
  EXPORT: 'Export',
  STOP: 'Stop',
  RETRY: 'Retry',
  REMOVE: 'Remove',
  REQUEUE: 'Requeue',
  PURGE: 'Purge',
  ELEVATION: 'Elevation',
  QUARANTINE_READ: 'Read parked failures',
};

export const AUDIT_ACTION_TONE: Record<string, AuditTone> = {
  STOP: 'danger',
  REMOVE: 'danger',
  PURGE: 'danger',
  RETRY: 'warning',
  REQUEUE: 'warning',
  LIST: 'accent',
  VIEW: 'accent',
  EXPORT: 'accent',
  ELEVATION: 'accent',
  QUARANTINE_READ: 'accent',
};

export const AUDIT_OUTCOMES = [
  'ALL', 'OK', 'INTENT', 'STOPPED', 'STOP_REQUESTED', 'CANCELLED_OTHER', 'RETRIED', 'REMOVED',
  'REQUEUED', 'VANISHED', 'EXPIRED', 'CONFLICT', 'FORBIDDEN', 'ERROR',
] as const;

export const AUDIT_OUTCOME_LABEL: Record<string, string> = {
  ALL: 'All outcomes',
  OK: 'OK',
  INTENT: 'Intent recorded',
  STOPPED: 'Stopped',
  STOP_REQUESTED: 'Stop requested',
  CANCELLED_OTHER: 'Cancelled (other)',
  RETRIED: 'Retried',
  REMOVED: 'Removed',
  REQUEUED: 'Requeued',
  VANISHED: 'Vanished',
  EXPIRED: 'Expired',
  CONFLICT: 'Conflict',
  FORBIDDEN: 'Forbidden',
  ERROR: 'Error',
  NOT_FOUND: 'Not found',
  NOT_REMOVED: 'Not removed',
  ALREADY_REQUEUED: 'Already requeued',
  ALREADY_APPLIED: 'Already applied',
};

export const AUDIT_OUTCOME_TONE: Record<string, AuditTone> = {
  OK: 'success',
  STOPPED: 'success',
  CANCELLED_OTHER: 'success',
  RETRIED: 'success',
  REMOVED: 'success',
  REQUEUED: 'success',
  STOP_REQUESTED: 'warning',
  VANISHED: 'warning',
  EXPIRED: 'warning',
  INTENT: 'neutral',
  CONFLICT: 'danger',
  FORBIDDEN: 'danger',
  ERROR: 'danger',
  NOT_FOUND: 'danger',
  NOT_REMOVED: 'danger',
};

function titleCaseEnum(value: string): string {
  return value
    .toLowerCase()
    .split(/[_\s]+/)
    .filter(Boolean)
    .map((part) => part.charAt(0).toUpperCase() + part.slice(1))
    .join(' ');
}

export function auditActionLabel(value: string): string {
  return (AUDIT_ACTION_LABEL[value] ?? titleCaseEnum(value)) || value;
}

export function auditOutcomeLabel(value: string): string {
  return (AUDIT_OUTCOME_LABEL[value] ?? titleCaseEnum(value)) || value;
}

export function auditActionTone(value: string): AuditTone {
  return AUDIT_ACTION_TONE[value] ?? 'neutral';
}

export function auditOutcomeTone(value: string): AuditTone {
  return AUDIT_OUTCOME_TONE[value] ?? 'neutral';
}
