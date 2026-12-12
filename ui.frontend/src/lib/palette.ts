import type { Job } from '../api/types';

/**
 * Command palette ranking (F3.6).
 *
 * A plain scored matcher over strings the console already holds. Deliberately
 * no `eval`, no generated regex and no dynamic import: CSP forbids the first two
 * and the clientlib is a single IIFE, so the third would not help.
 *
 * Scoring, highest first:
 *   exact      1000
 *   prefix      500 − length
 *   word prefix 350 − length   ("fail" → "Today's failures")
 *   substring   200 − index
 *   subsequence 100 − gaps     (only for queries of two characters or more)
 *
 * A multi-word query is split into tokens; every token has to match somewhere,
 * and the scores add. That is what makes "fail today" find "Today's failures".
 */

export interface PaletteEntry {
  id: string;
  label: string;
  hint?: string;
  /** Extra searchable text: ids, topics, group names. */
  keywords?: string;
  group: string;
  kind: 'command' | 'job';
  run: () => void;
}

export interface RankedEntry {
  entry: PaletteEntry;
  score: number;
}

const WORD_BREAK = /[\s\-_/:.,()[\]"'’]+/;

export function scoreMatch(query: string, text: string): number {
  if (!query) return 1;
  const needle = query.toLowerCase();
  const haystack = text.toLowerCase();
  if (!needle || !haystack) return 0;
  if (haystack === needle) return 1000;
  if (haystack.startsWith(needle)) return 500 - Math.min(200, haystack.length - needle.length);
  const at = haystack.indexOf(needle);
  if (at >= 0) {
    const boundary = at === 0 || WORD_BREAK.test(haystack.charAt(at - 1));
    if (boundary) return 350 - Math.min(100, haystack.length - needle.length);
    // A plain substring still beats a scattered subsequence: the letters are together.
    return Math.max(1, 200 - at);
  }
  if (needle.length >= 2) {
    const gaps = subsequenceGaps(needle, haystack);
    if (gaps !== null) return Math.max(1, 100 - gaps);
  }
  return 0;
}

/** Number of skipped characters when `needle` appears in order inside `haystack`, or null. */
function subsequenceGaps(needle: string, haystack: string): number | null {
  let cursor = 0;
  let gaps = 0;
  for (const char of needle) {
    const found = haystack.indexOf(char, cursor);
    if (found < 0) return null;
    gaps += found - cursor;
    cursor = found + 1;
  }
  return gaps;
}

/** Score one entry: the label is worth double, so a command beats a job id with the same letters. */
export function scoreEntry(query: string, entry: Pick<PaletteEntry, 'label' | 'hint' | 'keywords'>): number {
  const trimmed = query.trim();
  if (!trimmed) return 1;
  const tokens = trimmed.split(/\s+/).filter(Boolean);
  let total = 0;
  for (const token of tokens) {
    const labelScore = scoreMatch(token, entry.label);
    const contextScore = Math.max(
      scoreMatch(token, entry.hint ?? ''),
      scoreMatch(token, entry.keywords ?? ''),
    );
    if (labelScore === 0 && contextScore === 0) return 0;
    total += labelScore * 2 + contextScore;
  }
  return total;
}

export function rankEntries(entries: readonly PaletteEntry[], query: string, limit = 12): RankedEntry[] {
  const trimmed = query.trim();
  const scored: RankedEntry[] = [];
  entries.forEach((entry, index) => {
    const score = scoreEntry(trimmed, entry);
    if (score <= 0) return;
    // Empty query keeps the caller's order (views, then commands, then jobs).
    scored.push({ entry, score: trimmed ? score : 1_000 - index });
  });
  scored.sort((a, b) => (b.score - a.score) || a.entry.label.localeCompare(b.entry.label));
  return scored.slice(0, limit);
}

/** The job half of the palette: label, id, topic and state are all searchable. */
export function jobEntries(jobs: readonly Job[], run: (job: Job) => void): PaletteEntry[] {
  return jobs.map((job) => ({
    id: `job:${job.id}`,
    label: job.topicLabel,
    hint: `${job.state.toLowerCase()} · ${job.id}`,
    keywords: `${job.id} ${job.topic} ${job.queue ?? ''} ${job.state} ${job.vendorId ?? ''}`,
    group: 'Jobs',
    kind: 'job',
    run: () => run(job),
  }));
}

/** The id of the option that Enter would run. */
export function activeOptionId(entries: readonly RankedEntry[], index: number): string | undefined {
  if (!entries.length) return undefined;
  const clamped = Math.min(Math.max(0, index), entries.length - 1);
  return `ajm-palette-option-${clamped}`;
}

/** Arrow/Home/End arithmetic for the listbox; null when the key is not ours. */
export function nextOptionIndex(key: string, current: number, count: number): number | null {
  if (count <= 0) return null;
  const last = count - 1;
  const from = Math.min(Math.max(0, current), last);
  switch (key) {
    case 'ArrowDown':
      return from >= last ? 0 : from + 1;
    case 'ArrowUp':
      return from <= 0 ? last : from - 1;
    case 'Home':
      return 0;
    case 'End':
      return last;
    default:
      return null;
  }
}
