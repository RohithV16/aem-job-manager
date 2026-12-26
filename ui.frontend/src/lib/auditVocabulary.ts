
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
  'QUARANTINE_READ', 'REDACT', 'REDACTED', 'REDRIVE', 'JOB_TRIGGER', 'VIEW_SAVE', 'VIEW_DELETE',
  'RETENTION', 'ATTESTATION_EXPORT', 'RELAY',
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
  REDACT: 'Redact parked failure',
  REDACTED: 'Redaction completed',
  REDRIVE: 'Redrive',
  JOB_TRIGGER: 'Trigger job',
  VIEW_SAVE: 'Save view',
  VIEW_DELETE: 'Delete view',
  RETENTION: 'Retention',
  ATTESTATION_EXPORT: 'Export attestation',
  RELAY: 'Relay notification',
};

export const AUDIT_ACTION_TONE: Record<string, AuditTone> = {
  STOP: 'danger',
  REMOVE: 'danger',
  PURGE: 'danger',
  REDACT: 'warning',
  RETRY: 'warning',
  REQUEUE: 'warning',
  REDRIVE: 'warning',
  LIST: 'accent',
  VIEW: 'accent',
  EXPORT: 'accent',
  ELEVATION: 'accent',
  QUARANTINE_READ: 'accent',
  ATTESTATION_EXPORT: 'accent',
  RELAY: 'accent',
};

export const AUDIT_OUTCOMES = [
  'ALL', 'OK', 'INTENT', 'STOPPED', 'STOP_REQUESTED', 'CANCELLED_OTHER', 'RETRIED', 'REMOVED',
  'REQUEUED', 'REDRIVEN', 'VANISHED', 'EXPIRED', 'CONFLICT', 'FORBIDDEN', 'ERROR', 'NOT_FOUND',
  'NOT_REMOVED', 'ALREADY_REQUEUED', 'ALREADY_APPLIED', 'REFUSED', 'PARTIAL',
  'RELAY_QUEUED', 'RELAY_SENT', 'RELAY_FAILED', 'RELAY_FILTERED', 'RELAY_DISABLED',
  'RELAY_NOT_CONFIGURED', 'RELAY_CAP_REACHED', 'RELAY_QUEUE_FULL',
  // Defensive: no server producer today, kept so legacy/proxy rows still filter.
  'BLOCKED',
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
  REDRIVEN: 'Redriven',
  VANISHED: 'Vanished',
  EXPIRED: 'Expired',
  CONFLICT: 'Conflict',
  FORBIDDEN: 'Forbidden',
  ERROR: 'Error',
  NOT_FOUND: 'Not found',
  NOT_REMOVED: 'Not removed',
  ALREADY_REQUEUED: 'Already requeued',
  ALREADY_APPLIED: 'Already applied',
  REFUSED: 'Refused',
  PARTIAL: 'Partial',
  BLOCKED: 'Blocked',
  RELAY_QUEUED: 'Relay queued',
  RELAY_SENT: 'Relay sent',
  RELAY_FAILED: 'Relay failed',
  RELAY_FILTERED: 'Relay filtered',
  RELAY_DISABLED: 'Relay disabled',
  RELAY_NOT_CONFIGURED: 'Relay not configured',
  RELAY_CAP_REACHED: 'Relay cap reached',
  RELAY_QUEUE_FULL: 'Relay queue full',
};

export const AUDIT_OUTCOME_TONE: Record<string, AuditTone> = {
  OK: 'success',
  STOPPED: 'success',
  CANCELLED_OTHER: 'success',
  RETRIED: 'success',
  REMOVED: 'success',
  REQUEUED: 'success',
  REDRIVEN: 'success',
  STOP_REQUESTED: 'warning',
  VANISHED: 'warning',
  EXPIRED: 'warning',
  INTENT: 'neutral',
  CONFLICT: 'danger',
  FORBIDDEN: 'danger',
  ERROR: 'danger',
  NOT_FOUND: 'danger',
  NOT_REMOVED: 'danger',
  REFUSED: 'warning',
  PARTIAL: 'warning',
  BLOCKED: 'warning',
  RELAY_SENT: 'success',
  RELAY_FAILED: 'danger',
  RELAY_NOT_CONFIGURED: 'warning',
  RELAY_CAP_REACHED: 'warning',
  RELAY_QUEUE_FULL: 'warning',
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
