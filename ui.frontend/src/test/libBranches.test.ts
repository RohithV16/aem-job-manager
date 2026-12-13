import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { act, renderHook, waitFor } from '@testing-library/react';
import type { Job } from '../api/types';
import {
  bucketNow,
  classNames,
  clamp,
  formatDate,
  formatDuration,
  formatTime,
  plural,
  relativeTime,
  shortId,
  stateLabel,
  stateRank,
} from '../lib/format';
import {
  announceSelection,
  actionMessage,
  chunkIds,
  readiness,
  summarizeSelection,
} from '../lib/selection';
import {
  parseSavedViews,
  readSavedViews,
  saveView,
  slugViewId,
  uniqueViewName,
  viewsStorageKey,
  type SavedView,
} from '../lib/views';
import {
  announceStorageKey,
  readAnnounceEnabled,
  summarizeChanges,
  writeAnnounceEnabled,
} from '../lib/announce';
import { capabilityAllows, reasonFor, reasonLabel } from '../lib/actions';
import { copyText } from '../lib/clipboard';
import {
  assertMotionBudget,
  canAnimate,
  motionStorageKey,
  osPrefersReducedMotion,
  readMotionParam,
  resolveEffectiveMotion,
  resolvedMotionFromDom,
  useMotionPreference,
  useOsReducedMotion,
  writeMotionParam,
  writeStoredMotion,
} from '../lib/motion';
import {
  focusJobSearch,
  isTypingTarget,
  nextRowIndex,
  shellOwnsEvent,
  useShellShortcuts,
} from '../lib/keyboard';
import {
  adoptStoredState,
  jobDocumentTitle,
  normalizeTab,
  normalizeView,
  returnFocusTarget,
  useRoute,
} from '../lib/route';
import { readDensity, toggleColumn } from '../lib/columns';
import { refetchLoadedPages, jobsNewSinceStart, nextToken, remainingAvailable } from '../lib/cursor';
import { isInTriage, hasNoObservedProgress, isRetriesExhausted } from '../lib/triage';
import { rangeStart, readTab, writeTab } from '../lib/urlState';
import { scoreMatch } from '../lib/palette';
import { jobQueryFor } from '../lib/query';
import { defaultFilters, type Filters } from '../lib/urlState';

/**
 * Short-circuit paths that the happy-path suites never take: the "absent field", "empty
 * collection" and "storage threw" arm of each helper. Assertions are on the returned value or the
 * rendered text, never on the implementation.
 */

const capabilities = {
  role: 'admin' as const, canView: true, canStop: true, canRetry: true, canRemove: true,
  canRequeue: true, canViewAudit: true, canPurgeAudit: true, readOnlyMode: false, writable: true,
};

function job(over: Partial<Job> = {}): Job {
  return {
    id: 'job-1',
    topic: 'com/acme/import',
    topicLabel: 'Import',
    state: 'FAILED',
    slingState: 'ERROR',
    created: '2026-12-11T09:00:00Z',
    progressStep: 0,
    progressSteps: 4,
    retryCount: 0,
    numberOfRetries: 3,
    terminal: true,
    stoppable: false,
    retryable: false,
    removable: true,
    requeueable: true,
    allowedActions: ['REMOVE'],
    phases: [],
    ...over,
  } as Job;
}

describe('format: values a payload may be missing', () => {
  it('returns an em dash for an absent date and the raw value for an unparseable one', () => {
    expect(formatDate(undefined)).toBe('—');
    expect(formatDate(null)).toBe('—');
    expect(formatDate('not-a-date')).toBe('not-a-date');
    expect(formatTime(undefined)).toBe('—');
    expect(formatTime('nope')).toBe('nope');
  });

  it('renders a relative time at every magnitude and falls back to an absolute date', () => {
    const now = Date.now();
    expect(relativeTime(undefined)).toBe('—');
    expect(relativeTime('nope')).toBe('nope');
    // Seconds, hours and the month-plus fallback are the arms the table never reached.
    expect(relativeTime(now - 30_000)).toContain('second');
    expect(relativeTime(now - 3 * 3_600_000)).toContain('hour');
    expect(relativeTime(now - 40 * 86_400_000)).not.toContain('ago');
  });

  it('prints an em dash for an absent id and the raw state it cannot label', () => {
    expect(shortId('')).toBe('—');
    expect(stateLabel('UNKNOWN')).toBe('Unknown');
    expect(stateLabel('SOMETHING_NEW')).toBe('SOMETHING_NEW');
    expect(stateRank('STOPPED')).toBe(3);
    expect(stateRank('SUCCEEDED')).toBe(4);
  });

  it('pluralises, clamps and joins without inventing separators', () => {
    expect(plural(1, 'job')).toBe('job');
    expect(plural(2, 'job')).toBe('jobs');
    expect(plural(2, 'match', 'matches')).toBe('matches');
    expect(clamp(11, 0, 10)).toBe(10);
    expect(classNames('a', false, undefined, 'b')).toBe('a b');
    expect(formatDuration(3_930_000)).toBe('1h 5m');
  });

  it('buckets the server clock and falls back when the payload has none', () => {
    expect(bucketNow(undefined, 30_000, 60_000)).toBe(60_000);
    expect(bucketNow('2026-12-11T09:00:05Z', 30_000)).toBe(Date.parse('2026-12-11T09:00:00Z'));
    expect(bucketNow('not-a-date', 1_000, 5_000)).toBe(5_000);
  });
});

describe('selection: the paths an empty or blocked selection takes', () => {
  it('treats a non-positive chunk size as one batch', () => {
    expect(chunkIds(['a', 'b'], 0)).toEqual([['a', 'b']]);
    expect(chunkIds([], 0)).toEqual([]);
  });

  it('reports an action with nothing to skip and names the first reason', () => {
    const ready = readiness('REMOVE', [job()], [], capabilities);
    expect(actionMessage(ready)).toBe('1 can be acted on');

    const blocked = readiness('REMOVE', [], ['gone'], capabilities);
    expect(actionMessage(blocked)).toContain('no longer visible');
  });

  it('counts orphaned ids in the live-region sentence without naming an action', () => {
    const summary = summarizeSelection({ mode: 'explicit', ids: ['a', 'gone'] }, ['a'], 2);
    expect(announceSelection(summary)).toContain('no longer visible');
    expect(announceSelection(summary, 'REMOVE', readiness('REMOVE', [job()], ['gone'], capabilities)))
      .toContain('1 actionable');
    expect(summarizeSelection({ mode: 'explicit', ids: ['a'] }, ['a'], 1).selected).toBe(1);
  });
});

describe('views: stored payloads that predate the current shape', () => {
  beforeEach(() => window.localStorage.clear());

  it('scopes storage to a named instance and falls back to "unknown"', () => {
    expect(viewsStorageKey(undefined)).toBe('ajm.unknown.views');
    expect(viewsStorageKey('  ')).toBe('ajm.unknown.views');
  });

  it('refuses an empty name and finds a slug for punctuation only', () => {
    expect(uniqueViewName('   ', [])).toBe('');
    expect(slugViewId('!!!')).toBe('view');
  });

  it('keeps counting suffixes until it finds a free id', () => {
    const taken = ['needs-triage', 'needs-triage-2', 'needs-triage-3'];
    expect(slugViewId('needs triage', taken)).toBe('needs-triage-4');
  });

  it('drops entries that are not objects and entries with no filters', () => {
    const stored = JSON.stringify([
      null,
      'a string',
      { id: 'no-filters', name: 'No filters' },
      { id: 'ok', name: 'Broken now', filters: defaultFilters, savedAt: 1 },
    ]);
    const parsed = parseSavedViews(stored);
    expect(parsed.map((view) => view.id)).toEqual(['ok']);
    expect(parseSavedViews('not json')).toEqual([]);
    expect(parseSavedViews('{}')).toEqual([]);
  });

  it('updates the second of two saved views in place', () => {
    const existing: SavedView[] = [
      { id: 'first', name: 'First', filters: defaultFilters, savedAt: 1 },
      { id: 'second', name: 'Second', filters: defaultFilters, savedAt: 2 },
    ];
    const result = saveView(existing, 'second', { ...defaultFilters, q: 'x' }, 9);
    expect(result.view?.id).toBe('second');
    expect(result.views[1].filters.q).toBe('x');
    expect(result.views[0].name).toBe('First');
  });

  it('reads no views when storage itself throws', () => {
    const spy = vi.spyOn(window.localStorage, 'getItem').mockImplementation(() => {
      throw new Error('storage disabled');
    });
    expect(readSavedViews('instance-1')).toEqual([]);
    spy.mockRestore();
  });
});

describe('announce: unknown states and an unavailable store', () => {
  it('sorts states it has no order for last and still counts them', () => {
    const text = summarizeChanges([
      { id: 'a', label: 'Alpha', from: 'ACTIVE', to: 'GIVEN_UP' },
      { id: 'b', label: 'Beta', from: 'ACTIVE', to: 'FAILED' },
    ]);
    expect(text).toContain('1 failed');
    expect(text).toContain('1 given up');
    expect(text.indexOf('failed')).toBeLessThan(text.indexOf('given up'));
  });

  it('scopes the preference key and records the off choice', () => {
    expect(announceStorageKey(undefined)).toBe('ajm.unknown.announce');
    writeAnnounceEnabled('instance-1', false);
    expect(window.localStorage.getItem('ajm.instance-1.announce')).toBe('off');
    expect(readAnnounceEnabled('instance-1')).toBe(false);
    writeAnnounceEnabled('instance-1', true);
    expect(readAnnounceEnabled('instance-1')).toBe(true);
  });

  it('keeps the announcer on when storage cannot be read', () => {
    const spy = vi.spyOn(window.localStorage, 'getItem').mockImplementation(() => {
      throw new Error('storage disabled');
    });
    expect(readAnnounceEnabled('instance-1')).toBe(true);
    spy.mockRestore();
  });
});

describe('actions: a payload without the effective write mode', () => {
  it('falls back to the raw read-only switch for the reason', () => {
    const legacy = { ...capabilities, canRemove: false, writable: undefined } as unknown as typeof capabilities;
    expect(reasonFor(job(), 'REMOVE', legacy)).toBe('ROLE_TOO_LOW');
    const readOnly = { ...legacy, readOnlyMode: true };
    expect(reasonFor(job(), 'REMOVE', readOnly)).toBe('READ_ONLY');
    expect(capabilityAllows('REMOVE', readOnly)).toBe(false);
  });

  it('prints a reason it has no label for instead of dropping it', () => {
    expect(reasonLabel('SOMETHING_ELSE' as never)).toBe('SOMETHING_ELSE');
    expect(reasonLabel(undefined)).toBe('Not available');
  });
});

describe('clipboard: environments that only have one of the two paths', () => {
  afterEach(() => {
    document.body.innerHTML = '';
  });

  it('reads the Clipboard API out of the environment when one is supplied', async () => {
    let written = '';
    const ok = await copyText('text', { clipboard: { writeText: async (value) => { written = value; } } });
    expect(ok).toBe(true);
    expect(written).toBe('text');
  });

  it('accepts an explicitly undefined Clipboard API and uses the document it was given', async () => {
    const ok = await copyText('text', { clipboard: undefined, document });
    // jsdom does not implement execCommand, so the legacy path reports failure rather than throwing.
    expect(ok).toBe(false);
  });

  it('returns false when there is no document to copy from', async () => {
    await expect(copyText('text', { clipboard: undefined, document: undefined })).resolves.toBe(false);
  });

  it('returns false when the selection call itself throws', async () => {
    const spy = vi.spyOn(HTMLTextAreaElement.prototype, 'select').mockImplementation(() => {
      throw new Error('selection refused');
    });
    await expect(copyText('text', { clipboard: undefined, document, execCommand: () => true })).resolves.toBe(false);
    spy.mockRestore();
    // The temporary node is removed in `finally` even when the copy threw.
    expect(document.querySelector('textarea')).toBeNull();
  });
});

describe('motion: preferences and the DOM is the truth', () => {
  beforeEach(() => {
    window.localStorage.clear();
    window.history.replaceState(null, '', '/');
  });

  it('scopes the storage key and drops the default from the URL', () => {
    expect(motionStorageKey(undefined)).toBe('ajm.unknown.motion');
    writeMotionParam('full');
    expect(window.location.search).toBe('');
    writeMotionParam('off');
    expect(window.location.search).toBe('?motion=off');
    expect(readMotionParam('?motion=off')).toBe('off');
    expect(readMotionParam('?motion=loud')).toBeUndefined();
    writeStoredMotion(undefined, 'off');
    expect(window.localStorage.getItem('ajm.unknown.motion')).toBe('off');
  });

  it('caps at subtle when the OS asks for reduced motion, but never raises off', () => {
    expect(resolveEffectiveMotion('full', true)).toBe('subtle');
    expect(resolveEffectiveMotion('off', true)).toBe('off');
    expect(resolveEffectiveMotion('full', false)).toBe('full');
  });

  it('validates a declared duration only in development', () => {
    expect(() => assertMotionBudget(120, 'row enter')).not.toThrow();
    expect(() => assertMotionBudget(120, 'row enter', false)).not.toThrow();
    expect(() => assertMotionBudget(Number.NaN, 'row enter')).toThrow(/invalid duration/);
    expect(() => assertMotionBudget(-1, 'row enter')).toThrow(/invalid duration/);
    expect(() => assertMotionBudget(500, 'row enter')).toThrow(/above the/);
  });

  it('answers "no" to reduced motion when there is no window to ask', () => {
    expect(osPrefersReducedMotion(undefined)).toBe(false);
  });

  it('reads the level from the shell element itself or from an ancestor', () => {
    const shell = document.createElement('div');
    shell.className = 'ajm-shell';
    shell.setAttribute('data-motion', 'subtle');
    const child = document.createElement('span');
    shell.appendChild(child);
    document.body.append(shell);

    expect(resolvedMotionFromDom(shell)).toBe('subtle');
    expect(resolvedMotionFromDom(child)).toBe('subtle');
    expect(resolvedMotionFromDom(null)).toBeUndefined();
    expect(canAnimate(shell)).toBe(false);

    shell.setAttribute('data-motion', 'full');
    expect(canAnimate(shell)).toBe(true);
    shell.remove();
  });

  it('shrinks the first paint when the OS already reduced motion', () => {
    const reduce = () => ({ matches: true, addEventListener: () => undefined, removeEventListener: () => undefined }) as unknown as MediaQueryList;
    Object.defineProperty(window, 'matchMedia', { configurable: true, value: reduce });
    expect(renderHook(() => useOsReducedMotion()).result.current).toBe(true);
    delete (window as unknown as Record<string, unknown>).matchMedia;
  });

  it('adopts a level a shared link carries and remembers it for the instance', async () => {
    // A link written before motion moved to storage: adopting it is `adoptStoredState`'s job, and
    // afterwards the preference is read from storage like any other.
    window.history.replaceState(null, '', '/?motion=off');
    const route = adoptStoredState();
    expect(route.filters).toBeDefined();
    expect(window.location.search).toBe('');

    const { result } = renderHook(() => useMotionPreference('instance-1'));
    expect(result.current.requested).toBe('off');
    expect(result.current.source).toBe('stored');
  });

  it('adopts the stored level once the instance is known', async () => {
    window.localStorage.setItem('ajm.instance-1.motion', 'subtle');
    const { result } = renderHook(() => useMotionPreference('instance-1'));
    await waitFor(() => expect(result.current.requested).toBe('subtle'));
    expect(result.current.source).toBe('stored');
  });

  it('persists a deliberate choice to storage, not the address bar', () => {
    const { result } = renderHook(() => useMotionPreference('instance-1'));
    act(() => result.current.set('off'));
    expect(result.current.requested).toBe('off');
    expect(result.current.source).toBe('user');
    expect(window.localStorage.getItem('ajm.instance-1.motion')).toBe('off');
    // The URL contract keeps only the open job, so a preference must not leak into it.
    expect(window.location.search).toBe('');
  });
});

describe('keyboard: events that must not be intercepted', () => {
  afterEach(() => {
    document.body.innerHTML = '';
    window.history.replaceState(null, '', '/');
  });

  it('treats an absent target and a non-element target as not typing', () => {
    expect(isTypingTarget(null)).toBe(false);
    expect(isTypingTarget({} as EventTarget)).toBe(false);
    expect(shellOwnsEvent(null)).toBe(false);
    expect(shellOwnsEvent({} as EventTarget)).toBe(false);
  });

  it('recognises a contenteditable region and an input without a declared type', () => {
    const editable = document.createElement('div');
    editable.setAttribute('contenteditable', 'true');
    const child = document.createElement('span');
    editable.appendChild(child);
    document.body.append(editable);
    expect(isTypingTarget(child)).toBe(true);

    // A payload built before `type` was read: an INPUT whose type is not set still counts as text.
    const bare = Object.create(null) as Record<string, unknown>;
    Object.assign(bare, {
      tagName: 'INPUT',
      type: undefined,
      isContentEditable: false,
      closest: () => null,
    });
    expect(isTypingTarget(bare as unknown as EventTarget)).toBe(true);
  });

  it('does not bind any key when the shortcuts are disabled', () => {
    const onPalette = vi.fn();
    renderHook(() => useShellShortcuts({ onPalette, onSearch: vi.fn(), enabled: false }));
    act(() => {
      document.body.dispatchEvent(new KeyboardEvent('keydown', { key: 'k', metaKey: true, bubbles: true }));
    });
    expect(onPalette).not.toHaveBeenCalled();
  });

  it('ignores a prevented event, an event from outside the shell, and a dialog’s screen', () => {
    const onPalette = vi.fn();
    renderHook(() => useShellShortcuts({ onPalette }));

    const prevented = new KeyboardEvent('keydown', { key: 'k', metaKey: true, bubbles: true, cancelable: true });
    prevented.preventDefault();
    act(() => { document.body.dispatchEvent(prevented); });
    expect(onPalette).not.toHaveBeenCalled();

    const outside = document.createElement('div');
    document.body.append(outside);
    act(() => {
      outside.dispatchEvent(new KeyboardEvent('keydown', { key: 'k', metaKey: true, bubbles: true }));
    });
    expect(onPalette).not.toHaveBeenCalled();

    const dialog = document.createElement('div');
    dialog.className = 'ajm-modal';
    dialog.setAttribute('role', 'dialog');
    dialog.setAttribute('aria-modal', 'true');
    document.body.append(dialog);
    act(() => {
      dialog.dispatchEvent(new KeyboardEvent('keydown', { key: 'k', metaKey: true, bubbles: true }));
    });
    expect(onPalette).not.toHaveBeenCalled();

    dialog.remove();
    onPalette.mockClear();
    act(() => {
      document.body.dispatchEvent(new KeyboardEvent('keydown', { key: 'k', metaKey: true, bubbles: true }));
    });
    expect(onPalette).toHaveBeenCalledTimes(1);
  });

  it('leaves the palette key alone when the shell has no such command, and ignores shifted chords', () => {
    const onSearch = vi.fn();
    renderHook(() => useShellShortcuts({ onSearch }));
    act(() => {
      document.body.dispatchEvent(new KeyboardEvent('keydown', { key: 'k', metaKey: true, bubbles: true }));
    });
    expect(onSearch).not.toHaveBeenCalled();

    const onPalette = vi.fn();
    renderHook(() => useShellShortcuts({ onPalette }));
    act(() => {
      document.body.dispatchEvent(new KeyboardEvent('keydown', { key: 'k', metaKey: true, shiftKey: true, bubbles: true }));
    });
    expect(onPalette).not.toHaveBeenCalled();
  });

  it('only takes the slash key when it is not part of a chord or a text field', () => {
    const onSearch = vi.fn();
    renderHook(() => useShellShortcuts({ onSearch }));

    act(() => {
      document.body.dispatchEvent(new KeyboardEvent('keydown', { key: '/', metaKey: true, bubbles: true }));
    });
    act(() => {
      document.body.dispatchEvent(new KeyboardEvent('keydown', { key: '/', altKey: true, bubbles: true }));
    });
    expect(onSearch).not.toHaveBeenCalled();

    const input = document.createElement('input');
    document.body.append(input);
    act(() => {
      input.dispatchEvent(new KeyboardEvent('keydown', { key: '/', bubbles: true }));
    });
    expect(onSearch).not.toHaveBeenCalled();

    act(() => {
      document.body.dispatchEvent(new KeyboardEvent('keydown', { key: '/', bubbles: true }));
    });
    expect(onSearch).toHaveBeenCalledTimes(1);
  });

  it('does not prevent a slash when the shell has nothing to focus', () => {
    renderHook(() => useShellShortcuts({}));
    const event = new KeyboardEvent('keydown', { key: '/', bubbles: true, cancelable: true });
    act(() => { document.body.dispatchEvent(event); });
    expect(event.defaultPrevented).toBe(false);
  });

  it('reports whether the job search box exists, and focuses it when it does', () => {
    expect(focusJobSearch()).toBe(false);
    const field = document.createElement('div');
    field.className = 'ajm-field--search';
    const input = document.createElement('input');
    field.appendChild(input);
    document.body.append(field);
    expect(focusJobSearch()).toBe(true);
    expect(document.activeElement).toBe(input);
  });

  it('clamps a negative row index rather than returning it', () => {
    expect(nextRowIndex('ArrowUp', 0, 3)).toBe(0);
    expect(nextRowIndex('PageUp', 1, 3, 10)).toBe(0);
  });
});

describe('route: the controller’s no-op and history paths', () => {
  beforeEach(() => {
    window.history.replaceState(null, '', '/content/dashboard.html');
  });

  it('normalises an absent tab, a bad view and an empty title', () => {
    expect(normalizeTab(null)).toBe('jobs');
    expect(normalizeTab('#/audit')).toBe('audit');
    expect(normalizeView('  Needs Triage!  ')).toBeNull();
    expect(normalizeView('needs-triage')).toBe('needs-triage');
    expect(jobDocumentTitle('')).toBe('Jobs · AEM Job Manager');
    expect(jobDocumentTitle('  Import  ')).toBe('Import · AEM Job Manager');
  });

  it('sends focus to the table when the row is gone or nothing was captured', () => {
    expect(returnFocusTarget(null, ['a'])).toEqual({ kind: 'table' });
    expect(returnFocusTarget({ jobId: 'gone', index: 2, scrollTop: 0 }, ['a'])).toEqual({ kind: 'table' });
    expect(returnFocusTarget({ jobId: 'a', index: 0, scrollTop: 0 }, ['a']))
      .toEqual({ kind: 'row', jobId: 'a' });
  });

  it('writes nothing when a commit would not change the route', () => {
    const push = vi.spyOn(window.history, 'pushState');
    const { result } = renderHook(() => useRoute());
    act(() => result.current.setFilters(defaultFilters));
    expect(push).not.toHaveBeenCalled();
    push.mockRestore();
  });

  it('switches tabs, drops the open job, and pushes or replaces as asked', () => {
    const { result } = renderHook(() => useRoute());

    act(() => result.current.openJob('job-1'));
    expect(result.current.route.jobId).toBe('job-1');

    act(() => result.current.setTab('audit'));
    expect(result.current.route.tab).toBe('audit');
    expect(result.current.route.jobId).toBeNull();
    expect(window.location.hash).toBe('#/audit');

    act(() => result.current.setTab('jobs'));
    expect(result.current.route.tab).toBe('jobs');

    act(() => result.current.setFilters({ ...defaultFilters, q: 'import' }));
    expect(result.current.route.filters.q).toBe('import');

    act(() => result.current.applyView(defaultFilters, 'needs-triage'));
    expect(result.current.route.view).toBe('needs-triage');

    act(() => result.current.applyView(defaultFilters, null, { replace: true }));
    expect(result.current.route.view).toBeNull();
  });

  it('ignores an id it cannot normalise', () => {
    const { result } = renderHook(() => useRoute());
    act(() => result.current.openJob('   '));
    expect(result.current.route.jobId).toBeNull();
  });

  it('steps back instead of rewriting history when this document opened the job', () => {
    const back = vi.spyOn(window.history, 'back').mockImplementation(() => undefined);
    const { result } = renderHook(() => useRoute());
    act(() => result.current.openJob('job-1'));
    act(() => result.current.closeJob());
    expect(back).toHaveBeenCalledTimes(1);
    back.mockRestore();
  });

  it('follows the address bar on a popstate it did not push', () => {
    const { result } = renderHook(() => useRoute());
    window.history.replaceState(null, '', '/content/dashboard.html?scope=all');
    act(() => { window.dispatchEvent(new PopStateEvent('popstate')); });
    expect(result.current.route.filters.scope).toBe('all');

    // A second event for the same address is a no-op, not a re-render with a new object.
    const before = result.current.route;
    act(() => { window.dispatchEvent(new PopStateEvent('popstate')); });
    expect(result.current.route).toBe(before);
  });
});

describe('cursor, triage, columns, url and query edges', () => {
  it('refreshes nothing from an empty page chain', async () => {
    const fetchPage = vi.fn();
    await expect(refetchLoadedPages([], fetchPage)).resolves.toEqual({ pages: [], pageParams: [], expired: false });
    expect(fetchPage).not.toHaveBeenCalled();
  });

  it('never counts a row with no creation date as new', () => {
    expect(jobsNewSinceStart([job({ created: undefined })], new Set(), 0)).toEqual([]);
    expect(nextToken(undefined)).toBeUndefined();
    expect(remainingAvailable(10, 12)).toBe(0);
  });

  it('answers the triage predicates for the shapes a poll can produce', () => {
    expect(isRetriesExhausted(job({ numberOfRetries: 0 }))).toBe(false);
    expect(hasNoObservedProgress(job({ state: 'ACTIVE' }))).toBe(false);
    expect(isInTriage('not-a-bucket' as never, job(), undefined, 0)).toBe(false);
    expect(isInTriage('exhausted', job({ retryCount: 3, numberOfRetries: 3 }), undefined, 0)).toBe(true);
  });

  it('restores a required column and reads a density that was never stored', () => {
    expect(toggleColumn(['select', 'job', 'actions'], 'select')).toContain('select');
    expect(readDensity('never-written')).toBe('comfortable');
  });

  it('computes every range boundary and writes the tab hash', () => {
    expect(rangeStart('6h')).not.toBeUndefined();
    expect(rangeStart('24h')).not.toBeUndefined();
    expect(rangeStart('7d')).not.toBeUndefined();
    window.history.replaceState(null, '', '/content/dashboard.html');
    window.location.hash = '#/unknown';
    expect(readTab()).toBe('jobs');
    writeTab('about');
    expect(window.location.hash).toBe('#/about');
  });

  it('scores an empty query as a match and a single letter that is absent as nothing', () => {
    expect(scoreMatch('', 'anything')).toBe(1);
    expect(scoreMatch('z', 'abc')).toBe(0);
  });

  it('derives the vendor scope from the scope value when no vendor is set', () => {
    const filters: Filters = { ...defaultFilters, scope: 'vendor:acme', vendor: '' };
    expect(jobQueryFor(filters, 100)).toMatchObject({ scope: 'vendor', vendor: 'acme' });
  });

  it('omits the request fields the filters do not set', () => {
    const filters: Filters = { ...defaultFilters, scope: 'all', vendor: '', topics: [], q: '', group: '' };
    const query = jobQueryFor(filters, 100);
    expect(query.vendor).toBeUndefined();
    expect(query.q).toBeUndefined();
    expect(query.group).toBeUndefined();
    expect(query.topics).toEqual([]);
  });
});
