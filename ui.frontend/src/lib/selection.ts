import type { ActionReason, Capabilities, Job, JobActionName } from '../api/types';
import { canAct, reasonFor, reasonLabel } from './actions';

/**
 * Honest selection (F3.5).
 *
 * The bar must state exactly what the endpoint will touch. Three facts make
 * that hard, and each has one owner here:
 *
 *   - only *visible, loaded* rows can be sent, so a selection can be wider than
 *     what any request can carry;
 *   - eligibility is the server's per-job matrix, never a local rule;
 *   - an id can survive a poll that removed its row (orphaned) and must still be
 *     counted — as skipped, with the reason.
 *
 * `allMatching` is a mode, not a second selection: it means "every loaded row
 * matching the current filters". Rows the server has not handed out yet are
 * reported as `notLoaded`, never silently implied.
 */

export type SelectionMode = 'explicit' | 'allMatching';

export interface SelectionState {
  mode: SelectionMode;
  ids: string[];
}

export const EMPTY_SELECTION: SelectionState = { mode: 'explicit', ids: [] };

/** Chunk size for one action request. Above this the console submits in batches. */
export const SUBMIT_CHUNK = 100;

export function toggleId(ids: readonly string[], id: string, checked: boolean): string[] {
  if (checked) return ids.includes(id) ? [...ids] : [...ids, id];
  return ids.filter((value) => value !== id);
}

export function chunkIds(ids: readonly string[], size = SUBMIT_CHUNK): string[][] {
  if (size <= 0) return ids.length ? [[...ids]] : [];
  const chunks: string[][] = [];
  for (let index = 0; index < ids.length; index += size) {
    chunks.push(ids.slice(index, index + size));
  }
  return chunks;
}

export interface SelectionSummary {
  mode: SelectionMode;
  /** Ids the operator selected, including ones no longer on screen. */
  selected: number;
  /** Ids that are loaded and therefore sendable. */
  visible: number;
  /** Ids kept from earlier polls whose row is gone. Always skipped. */
  orphaned: number;
  /** Matching jobs the server has not handed out yet (allMatching only). */
  notLoaded: number;
}

export function summarizeSelection(
  state: SelectionState,
  visibleIds: readonly string[],
  available: number,
): SelectionSummary {
  const visibleSet = new Set(visibleIds);
  if (state.mode === 'allMatching') {
    return {
      mode: 'allMatching',
      selected: visibleIds.length,
      visible: visibleIds.length,
      orphaned: 0,
      notLoaded: Math.max(0, available - visibleIds.length),
    };
  }
  const orphaned = state.ids.filter((id) => !visibleSet.has(id)).length;
  return {
    mode: 'explicit',
    selected: state.ids.length,
    visible: state.ids.length - orphaned,
    orphaned,
    notLoaded: 0,
  };
}

export interface SkippedItem {
  jobId: string;
  /** Why the endpoint would refuse it, when the job is still known. */
  reason?: ActionReason;
  /** False for an orphaned id: its row is gone, so no per-job verdict exists. */
  visible: boolean;
}

export interface ActionReadiness {
  action: JobActionName;
  eligible: Job[];
  skipped: SkippedItem[];
  /** The first distinct reason among the skipped rows. */
  firstReason?: ActionReason;
  /** True when the request-level gate (role, read-only) refuses the whole action. */
  requestBlocked: boolean;
}

/**
 * What this action would do to the selection. `selectedJobs` are the loaded rows
 * that are selected; `orphanedIds` are the retained ids with no loaded row.
 */
export function readiness(
  action: JobActionName,
  selectedJobs: readonly Job[],
  orphanedIds: readonly string[],
  capabilities: Capabilities,
): ActionReadiness {
  const eligible: Job[] = [];
  const skipped: SkippedItem[] = [];
  for (const job of selectedJobs) {
    if (canAct(job, action, capabilities)) eligible.push(job);
    else skipped.push({ jobId: job.id, reason: reasonFor(job, action, capabilities), visible: true });
  }
  for (const id of orphanedIds) {
    skipped.push({ jobId: id, visible: false });
  }
  const firstReason = skipped.find((item) => item.reason)?.reason;
  // The request-level gate is separate from the per-job one: a viewer sees no button at all,
  // while an operator whose rows are all blocked sees a disabled button with the count.
  const requestBlocked = !capabilityFor(action, capabilities);
  return { action, eligible, skipped, firstReason, requestBlocked };
}

/** The request-level gate for one action, in one place. */
export function capabilityFor(action: JobActionName, capabilities: Capabilities): boolean {
  switch (action) {
    case 'REMOVE':
      return capabilities.canRemove;
    case 'STOP':
      return capabilities.canStop;
    case 'RETRY':
      return capabilities.canRetry;
    default:
      return capabilities.canRequeue;
  }
}

/** The per-action line: eligible count, skipped count, and the first reason in words. */
export function actionMessage(readinessResult: ActionReadiness): string {
  const skipped = readinessResult.skipped.length;
  if (!skipped) return `${readinessResult.eligible.length} can be acted on`;
  const reason = readinessResult.firstReason ? `: ${reasonLabel(readinessResult.firstReason)}` : '';
  const orphaned = readinessResult.skipped.filter((item) => !item.visible).length;
  const orphanNote = orphaned ? ` (${orphaned} no longer visible)` : '';
  return `${readinessResult.eligible.length} actionable · ${skipped} will be skipped${orphanNote}${reason}`;
}

/** The assertive-free live-region sentence for the current selection (F3.5 + F3.7). */
export function announceSelection(summary: SelectionSummary, action?: JobActionName, readinessResult?: ActionReadiness): string {
  if (summary.selected === 0) return 'Selection cleared';
  const base = `${summary.selected} job${summary.selected === 1 ? '' : 's'} selected`;
  const detail = summary.orphaned
    ? `, ${summary.orphaned} no longer visible and will be skipped`
    : '';
  if (!action || !readinessResult) return `${base}${detail}`;
  return `${base}${detail}. ${actionMessage(readinessResult)}`;
}
