import { useEffect, useMemo, useRef, useState } from 'react';
import { createPortal } from 'react-dom';
import { useInertBackground } from '../lib/useInertBackground';
import { closeOpenDisclosures } from '../lib/useDismissDetails';
import { closePalette, usePaletteOpen } from '../lib/paletteStore';
import { Search } from 'lucide-react';
import type { Job } from '../api/types';
import {
  activeOptionId,
  jobEntries,
  nextOptionIndex,
  rankEntries,
  type PaletteEntry,
} from '../lib/palette';

  /** Focus target after a route-changing palette command. */
function focusMainContent(): void {
  const main = document.getElementById('ajm-main');
  if (main) {
    main.tabIndex = -1;
    main.focus({ preventScroll: true });
    return;
  }
  const heading = document.querySelector<HTMLElement>('main h1[tabindex="-1"], h1[tabindex="-1"]');
  heading?.focus({ preventScroll: true });
}

function paletteEmptyText(query: string, searching: boolean, searchFailed: boolean): string {
  if (searching) return `Searching every job for “${query}”…`;
  if (searchFailed) return `The search failed, and no loaded job matches “${query}”.`;
  return `No command or job matches “${query}”.`;
}

/**
 * Command palette.
 *
 * A combobox that owns its own listbox: the input keeps DOM focus and points at
 * the active option with `aria-activedescendant`, which is the pattern screen
 * readers expect and the reason focus never leaves the text field while arrowing.
 *
 * It is portalled into `document.body` (wrapped in `.ajm-portal`) so the console's CSS variables
 * and dark theme apply, and it never imports anything dynamically — the clientlib is one IIFE.
 */
export function CommandPalette({
  open,
  commands,
  jobs,
  onSearchJobs,
  onOpenJob,
  onClose,
}: Readonly<{
  /** Controlled mode for tests; when omitted the palette subscribes to the shell's palette store. */
  open?: boolean;
  /** Static commands: views, tabs, refresh, theme, motion, copy link. */
  commands: PaletteEntry[];
  /** Jobs already loaded by the list — the first result set before a search answers. */
  jobs: Job[];

  /**
   * Search the whole job set, not only the loaded page. The callback receives the trimmed
   * query and an AbortSignal; the palette debounces and aborts stale requests itself.
   */
  onSearchJobs?: (query: string, signal: AbortSignal) => Promise<Job[]>;
  onOpenJob: (job: Job) => void;
  onClose?: () => void;
}>) {
  const storeOpen = usePaletteOpen();
  const isOpen = open ?? storeOpen;
  const [query, setQuery] = useState('');
  const [active, setActive] = useState(0);
  const [remoteJobs, setRemoteJobs] = useState<Job[]>([]);
  const [searching, setSearching] = useState(false);
  const [searchFailed, setSearchFailed] = useState(false);
  const inputRef = useRef<HTMLInputElement>(null);
  const returnFocus = useRef<HTMLElement | null>(null);
  const searchSequence = useRef(0);
  const onCloseRef = useRef<(() => void)>(onClose ?? closePalette);
  onCloseRef.current = onClose ?? closePalette;
  useInertBackground(isOpen);

  // A query is answered by the server against every scope, not just the rows on screen.
  // The debounce keeps a fast typist from issuing one request per keystroke, and aborting the
  // previous request means a slow answer can never overwrite a newer one.
  useEffect(() => {
    // Advance the clock before every early return too: clearing the query or closing the palette
    // must invalidate an answer that is already in flight.
    searchSequence.current += 1;
    const sequence = searchSequence.current;
    if (!isOpen) return undefined;
    const trimmed = query.trim();
    if (!onSearchJobs || trimmed.length < 2) {
      setRemoteJobs([]);
      setSearching(false);
      setSearchFailed(false);
      return undefined;
    }
    const controller = new AbortController();
    setSearching(true);
    const timer = window.setTimeout(() => {
      onSearchJobs(trimmed, controller.signal)
        .then((results) => {
          if (sequence !== searchSequence.current || controller.signal.aborted) return;
          setRemoteJobs(results);
          setSearchFailed(false);
        })
        .catch(() => {
          if (sequence !== searchSequence.current || controller.signal.aborted) return;
          setRemoteJobs([]);
          setSearchFailed(true);
        })
        .finally(() => {
          if (sequence === searchSequence.current && !controller.signal.aborted) setSearching(false);
        });
    }, 200);
    return () => {
      window.clearTimeout(timer);
      controller.abort();
    };
  }, [isOpen, query, onSearchJobs]);

  const mergedJobs = useMemo(() => {
    // Closed, the palette costs its hooks and nothing else: this used to map every loaded job and
    // sort the whole set on each shell render.
    if (!isOpen) return [];
    if (!query.trim()) return jobs;
    // The server answer wins; the loaded rows fill in anything it did not return (for example
    // an older instance where the query is ignored). Dedupe by id so a job appears once.
    const seen = new Set<string>();
    const merged: Job[] = [];
    for (const job of [...remoteJobs, ...jobs]) {
      if (seen.has(job.id)) continue;
      seen.add(job.id);
      merged.push(job);
    }
    return merged;
  }, [isOpen, jobs, query, remoteJobs]);

  const entries = useMemo(
    () => [...commands, ...jobEntries(mergedJobs, onOpenJob)],
    [commands, mergedJobs, onOpenJob],
  );
  const ranked = useMemo(() => rankEntries(entries, query, 14), [entries, query]);
  const safeActive = Math.min(active, Math.max(0, ranked.length - 1));

  // Opening remembers where focus came from; closing puts it back. Escape must never
  // leave a keyboard user on `<body>`. On the initial mount (`isOpen === false`) there is
  // nothing to restore: focusing main here stole focus and painted a focus ring on page load.
  const hasOpened = useRef(false);
  useEffect(() => {
    if (isOpen) {
      hasOpened.current = true;
      const activeElement = document.activeElement;
      // `<body>`/`<html>` are the default "nothing focused" state: restoring focus to them
      // would strand a keyboard user on the page root, so let close fall back to main.
      returnFocus.current =
        activeElement instanceof HTMLElement &&
        activeElement !== document.body &&
        activeElement !== document.documentElement
          ? activeElement
          : null;
      // The modal owns the screen; an open popover behind it must not stay painted underneath.
      closeOpenDisclosures();
      setQuery('');
      setActive(0);
      window.requestAnimationFrame(() => inputRef.current?.focus());
      return;
    }
    if (!hasOpened.current) return;
    hasOpened.current = false;
    const target = returnFocus.current;
    if (target?.isConnected) target.focus();
    else focusMainContent();
  }, [isOpen]);

  useEffect(() => {
    setActive(0);
  }, [query]);

  useEffect(() => {
    setActive((current) => Math.min(current, Math.max(0, ranked.length - 1)));
  }, [ranked.length]);

  // Escape, ⌘K/Ctrl-K and Tab belong to the dialog, not only to the text field: a click on the
  // footer or backdrop must not leave the modal without its keyboard exit.
  useEffect(() => {
    if (!isOpen) return undefined;
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key === 'Escape' || (event.key.toLowerCase() === 'k' && (event.metaKey || event.ctrlKey))) {
        event.preventDefault();
        event.stopPropagation();
        onCloseRef.current();
        return;
      }
      if (event.key === 'Tab') {
        // The palette is modal. Tab cycles among its own controls (in practice the single search
        // field); it never closes the dialog or walks into the inert page behind it.
        event.preventDefault();
        event.stopPropagation();
        const dialog = document.querySelector<HTMLElement>('.ajm-palette');
        if (!dialog) return;
        const focusable = Array.from(dialog.querySelectorAll<HTMLElement>(
          'a[href], button:not([disabled]), input:not([disabled]), select:not([disabled]), textarea:not([disabled]), [tabindex]:not([tabindex="-1"])',
        )).filter((node) => !node.hidden && node.closest('[hidden]') === null);
        if (focusable.length === 0) {
          inputRef.current?.focus();
          return;
        }
        const first = focusable[0];
        const last = focusable.at(-1) as HTMLElement;
        const active = document.activeElement;
        if (event.shiftKey && (active === first || !dialog.contains(active))) {
          last.focus();
        } else if (!event.shiftKey && (active === last || !dialog.contains(active))) {
          first.focus();
        }
      }
    };
    document.addEventListener('keydown', onKeyDown, true);
    return () => document.removeEventListener('keydown', onKeyDown, true);
  }, [isOpen]);

  const pendingFocus = useRef<{ outer: number | null; inner: number | null; timer: number | null }>({
    outer: null,
    inner: null,
    timer: null,
  });

  const cancelPendingFocus = () => {
    if (pendingFocus.current.outer !== null) {
      window.cancelAnimationFrame(pendingFocus.current.outer);
      pendingFocus.current.outer = null;
    }
    if (pendingFocus.current.inner !== null) {
      window.cancelAnimationFrame(pendingFocus.current.inner);
      pendingFocus.current.inner = null;
    }
    if (pendingFocus.current.timer !== null) {
      window.clearTimeout(pendingFocus.current.timer);
      pendingFocus.current.timer = null;
    }
  };

  useEffect(() => cancelPendingFocus, []);

  const runEntry = (entry: PaletteEntry | undefined) => {
    if (!entry) return;
    cancelPendingFocus();
    onCloseRef.current();
    const changesRoute = entry.kind === 'job' || entry.group === 'Navigate' || entry.group === 'Views';
    // Run after the close so a command that moves focus (open a job, change tab) wins.
    pendingFocus.current.outer = window.requestAnimationFrame(() => {
      pendingFocus.current.outer = null;
      entry.run();
      if (!changesRoute) return;
      const restoreIfLost = () => {
        const active = document.activeElement;
        if (!active || active === document.body) {
          focusMainContent();
        }
      };
      // The destination view may mount on a later frame than the command's route update; retry
      // once only if focus actually fell back to <body>.
      pendingFocus.current.inner = window.requestAnimationFrame(() => {
        pendingFocus.current.inner = null;
        restoreIfLost();
      });
      pendingFocus.current.timer = window.setTimeout(() => {
        pendingFocus.current.timer = null;
        restoreIfLost();
      }, 80);
    });
  };

  const onKeyDown = (event: React.KeyboardEvent<HTMLInputElement>) => {
    if (event.key === 'Enter') {
      event.preventDefault();
      runEntry(ranked[safeActive]?.entry);
      return;
    }
    const next = nextOptionIndex(event.key, active, ranked.length);
    if (next !== null) {
      event.preventDefault();
      setActive(next);
    }
  };

  if (!isOpen) return null;
  // Portalled to <body>, like the job dialog: AEM's layout panel carries a transform, which turns
  // `position: fixed` into a box inside the panel, and the overlay has to clear the AEM header.
  const host = document.body;

  return createPortal(
    <div className="ajm-portal ajm-portal--bare">
      {/* The native backdrop and dialog are siblings so the dialog is not nested in a control. */}
      <button
        type="button"
        className="ajm-palette-backdrop"
        aria-label="Close command palette"
        onMouseDown={() => onCloseRef.current()}
        onKeyDown={(event) => {
          if (event.key === 'Enter' || event.key === ' ') onCloseRef.current();
        }}
      />
      <dialog
        open
        className="ajm-palette"
        aria-modal="true"
        aria-label="Command palette"
        data-ajm-palette=""
      >
        <div className="ajm-palette__field">
          <span className="ajm-sr-only">Search commands and jobs</span>
          <Search size={15} aria-hidden="true" />
          <input
            ref={inputRef}
            type="text"
            role="combobox"
            aria-expanded="true"
            aria-controls="ajm-palette-listbox"
            aria-autocomplete="list"
            aria-activedescendant={activeOptionId(ranked, safeActive)}
            aria-label="Search commands and jobs"
            placeholder="Jump to a job, a view or a command…"
            value={query}
            autoComplete="off"
            spellCheck={false}
            onChange={(event) => setQuery(event.target.value)}
            onKeyDown={onKeyDown}
          />
        </div>

        <ul role="listbox" id="ajm-palette-listbox" aria-label="Commands and jobs" className="ajm-palette__list">
          {ranked.map((row, index) => (
            <li
              key={row.entry.id}
              id={`ajm-palette-option-${index}`}
              role="option"
              aria-selected={index === safeActive}
              className={`ajm-palette__option${index === safeActive ? ' is-active' : ''}`}
              onMouseEnter={() => setActive(index)}
              onMouseDown={(event) => {
                event.preventDefault();
                runEntry(row.entry);
              }}
            >
              <span className="ajm-palette__label">{row.entry.label}</span>
              {row.entry.hint ? <span className="ajm-palette__hint">{row.entry.hint}</span> : null}
              <span className="ajm-palette__group">{row.entry.group}</span>
            </li>
          ))}
        </ul>
        {ranked.length === 0 ? (
          <div className="ajm-palette__empty" role="status" aria-live="polite">
            {paletteEmptyText(query, searching, searchFailed)}
          </div>
        ) : null}

        <p className="ajm-palette__footer">
          <span>↑↓ move</span>
          <span>Enter run</span>
          <span>Esc close</span>
          <span className="ajm-palette__count">
            {searching ? 'searching…' : `${ranked.length} shown`}
          </span>
        </p>
      </dialog>
    </div>,
    host,
  );
}
