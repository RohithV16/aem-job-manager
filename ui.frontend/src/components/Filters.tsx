import { useEffect, useRef, useState } from 'react';
import type { ReactNode } from 'react';
import { Check, ChevronDown, Filter, FilterX, Search, X } from 'lucide-react';
import type { Capabilities, JobState, StateFilter, Summary, Topic } from '../api/types';
import { defaultFilters, filtersToQuery, type Filters, type Range } from '../lib/urlState';
import { JOB_STATES } from '../api/client';
import { stateLabel } from '../lib/format';
import { toggleState as toggle } from '../lib/filters';
import { closeOpenDisclosures } from '../lib/useDismissDetails';

/** Raw Sling states under the FAILED bucket; sent as `state=GIVEN_UP` / `state=DROPPED`. */
const RAW_STATES = ['GIVEN_UP', 'DROPPED'] as const;

const STATE_COUNT_KEY: Record<JobState, keyof Summary> = {
  ACTIVE: 'active',
  QUEUED: 'queued',
  SUCCEEDED: 'succeeded',
  FAILED: 'failed',
  STOPPED: 'stopped',
};

export function FiltersBar({
  filters,
  onChange,
  topics,
  capabilities,
  counts,
}: Readonly<{
  filters: Filters;
  onChange: (filters: Filters) => void;
  topics: Topic[];
  capabilities: Capabilities;
  /** Pre-filter facet counts for the current window; rendered on each status chip. */
  counts?: Summary;
}>) {
  const set = (patch: Partial<Filters>) => onChange({ ...filters, ...patch });

  /**
   * The search box is debounced: every keystroke used to fire `/list.model.json`, so typing a
   * topic name issued a request per character. The input keeps its own draft, and the filter is
   * committed once 300 ms pass without a keystroke. Filter changes that arrive from elsewhere (a
   * saved view, Clear filters) win over the draft.
   */
  const [draft, setDraft] = useState(filters.q);
  const committed = useRef(filters.q);
  /** Canonical identity of the last applied filter set, across every dimension, not just `q`. */
  const appliedQuery = useRef(filtersToQuery(filters));
  const latest = useRef({ filters, onChange });
  latest.current = { filters, onChange };
  useEffect(() => {
    const key = filtersToQuery(filters);
    if (key === appliedQuery.current) return;
    // An external filter identity (a saved view, Clear filters, another control) wins over the
    // draft and cancels any pending debounce so stale typed text cannot re-apply over the view.
    appliedQuery.current = key;
    committed.current = filters.q;
    setDraft(filters.q);
  }, [filters]);
  useEffect(() => {
    if (draft === committed.current) return undefined;
    const timer = window.setTimeout(() => {
      const next = { ...latest.current.filters, q: draft };
      committed.current = draft;
      appliedQuery.current = filtersToQuery(next);
      latest.current.onChange(next);
    }, 300);
    return () => window.clearTimeout(timer);
  }, [draft]);

  const toggleState = (state: StateFilter) => {
    set({ states: toggle(filters.states, state) });
  };
  const toggleRawState = (state: StateFilter) => {
    set({ rawStates: toggle(filters.rawStates, state) });
  };
  const stateFilterCount = filters.states.length + filters.rawStates.length;

  // The canonical serialisation omits every dimension at its default, so an empty query is the
  // one honest "nothing to reset" test. It covers hidden dimensions a hand-written condition missed.
  const pristine = filtersToQuery(filters) === filtersToQuery(defaultFilters);
  const writableStatus = writableStatusText(capabilities);

  const resetFilters = () => {
    // Reset the draft as well: when the committed `q` is already empty, the sync effect sees no
    // change and a pending debounce would re-apply the typed text on top of the pristine filters.
    committed.current = defaultFilters.q;
    appliedQuery.current = filtersToQuery(defaultFilters);
    setDraft(defaultFilters.q);
    onChange({ ...defaultFilters });
  };

  return (
    <section className="ajm-filters" aria-label="Filters">
      <div className="ajm-filters__row">
        <label className="ajm-field ajm-field--inline">
          <span className="ajm-field__label">
            <Filter size={14} /> Scope
          </span>
          <span className="ajm-field__control ajm-field__control--select">
            <select
              value={filters.scope}
              onChange={(event) => {
                set({ scope: event.target.value, topics: [], site: '' });
              }}
            >
              <option value="custom">Application jobs</option>
              <option value="ootb">Platform jobs</option>
              <option value="all">All jobs</option>
            </select>
            <ChevronDown size={14} className="ajm-field__chevron" aria-hidden="true" />
          </span>
        </label>

        <TopicPicker
          topics={topics}
          selected={filters.topics}
          onChange={(selected) => set({ topics: selected })}
        />

        <div className="ajm-field ajm-field--search">
          <label className="ajm-field__label" htmlFor="ajm-filter-search">Search</label>
          <span className="ajm-field__control">
            <Search size={15} className="ajm-field__icon" aria-hidden="true" />
            <input
              id="ajm-filter-search"
              type="search"
              placeholder="Search id, topic, queue or result…"
              value={draft}
              onChange={(event) => setDraft(event.target.value)}
            />
            {draft ? (
              <button
                type="button"
                className="ajm-field__clear"
                onClick={() => {
                  committed.current = '';
                  setDraft('');
                  set({ q: '' });
                }}
                aria-label="Clear search"
              >
                <X size={14} aria-hidden="true" />
              </button>
            ) : null}
          </span>
        </div>

        <label className="ajm-field ajm-field--inline">
          <span className="ajm-field__label">Window</span>
          <span className="ajm-field__control ajm-field__control--select">
            <select value={filters.range} onChange={(event) => set({ range: event.target.value as Range })}>
              <option value="1h">Last hour</option>
              <option value="6h">Last 6 hours</option>
              <option value="24h">Last 24 hours</option>
              <option value="7d">Last 7 days</option>
              <option value="all">All retained</option>
            </select>
            <ChevronDown size={14} className="ajm-field__chevron" aria-hidden="true" />
          </span>
        </label>

        <label className="ajm-field ajm-field--inline">
          <span className="ajm-field__label">Sort</span>
          <span className="ajm-field__control ajm-field__control--select">
            <select value={`${filters.sort}:${filters.order}`} onChange={(event) => {
              const [sort, order] = event.target.value.split(':');
              set({ sort, order: order as 'asc' | 'desc' });
            }}>
              <option value="created:desc">Newest first</option>
              <option value="created:asc">Oldest first</option>
              <option value="started:desc">Recently started</option>
              <option value="finished:desc">Recently finished</option>
              <option value="duration:desc">Longest first</option>
              <option value="state:asc">Status</option>
              <option value="topic:asc">Topic</option>
            </select>
            <ChevronDown size={14} className="ajm-field__chevron" aria-hidden="true" />
          </span>
        </label>
      </div>

      <div className="ajm-filters__row ajm-filters__row--chips">
        {/* This row is the console's only state control: its chips both filter and carry the
            window's facet counts, so the same state list is never rendered twice. */}
        <div className="ajm-status-filter">
          <fieldset className="ajm-chipset" aria-labelledby="ajm-status-legend">
            {/* One visible legend for the whole row: an aria-only group name left the chips reading
                as an unlabelled tab strip next to fields that all carry a label. */}
            <span className="ajm-chipset__legend ajm-field__label" id="ajm-status-legend">Status</span>
            {/* `All` is the clear, and the only chip that clears. Its accessible name says what it
                clears; its click empties the state set and touches no other filter. */}
            <button
              type="button"
              className={`ajm-chip ${stateFilterCount === 0 ? 'ajm-chip--active' : ''}`}
              aria-pressed={stateFilterCount === 0}
              aria-label="All states (clears the status filter)"
              onClick={() => set({ states: [], rawStates: [] })}
            >
              All
            </button>
            {JOB_STATES.map((state) => (
              <button
                key={state}
                type="button"
                className={`ajm-chip ${filters.states.includes(state) ? 'ajm-chip--active' : ''}`}
                aria-pressed={filters.states.includes(state)}
                aria-label={counts
                  ? `${stateLabel(state)} ${counts[STATE_COUNT_KEY[state]]}, in this window`
                  : stateLabel(state)}
                title={counts ? `${stateLabel(state)}: ${counts[STATE_COUNT_KEY[state]]} in this window` : undefined}
                onClick={() => toggleState(state)}
              >
                <span className={`ajm-dot ajm-dot--${state.toLowerCase()}`} aria-hidden="true" />
                {stateLabel(state)}
                {counts ? (
                  <> <span className="ajm-chip__count" aria-hidden="true">
                    {counts[STATE_COUNT_KEY[state]]}
                  </span></>
                ) : null}
              </button>
            ))}
            {/* Given up and Dropped are not two more peers of Active/Queued: they narrow FAILED by
                raw Sling state, so they sit in their own named group under a visible family label.
                Each chip keeps a self-describing name. */}
            <fieldset className="ajm-chipset__family" aria-labelledby="ajm-status-family">
              <span className="ajm-chipset__family-label ajm-field__label" id="ajm-status-family">Failed family</span>
              {RAW_STATES.map((state) => (
                <button
                  key={state}
                  type="button"
                  className={`ajm-chip ajm-chip--raw ${filters.rawStates.includes(state) ? 'ajm-chip--active' : ''}`}
                  aria-pressed={filters.rawStates.includes(state)}
                  aria-label={`Filter by the raw Sling state ${stateLabel(state)}`}
                  onClick={() => toggleRawState(state)}
                >
                  {stateLabel(state)}
                </button>
              ))}
            </fieldset>
          </fieldset>
        </div>
        <div className="ajm-filters__meta">
          {/* The matching total is printed by the list heading and table footer; repeating it
              here made three different totals on one screen. */}
          {stateFilterCount > 0 ? (
            <span>
              {stateFilterCount} state filter{stateFilterCount === 1 ? '' : 's'} applied
            </span>
          ) : null}
          <button
            type="button"
            className="ajm-link"
            onClick={resetFilters}
            disabled={pristine}
            title={pristine ? 'Filters are at their defaults' : 'Reset all filters to their defaults'}
          >
            <FilterX size={13} aria-hidden="true" /> Reset filters
          </button>
          {writableStatus ? (
            // A frozen console is not a role problem. Read-only mode is ON by default, so an
            // administrator sees exactly this state; telling them their role is read-only sends
            // them to the wrong place. 'role' language is kept for an actual insufficient role.
            <span className="ajm-readonly">{writableStatus}</span>
          ) : null}
        </div>
      </div>
    </section>
  );
}

function writableStatusText(capabilities: Capabilities): string | null {
  if (!capabilities.writable) return 'Writes are off (read-only mode)';
  if (!capabilities.canStop && !capabilities.canRetry) return 'Your role is read-only';
  return null;
}

function TopicPicker({
  topics,
  selected,
  onChange,
}: Readonly<{
  topics: Topic[];
  selected: string[];
  onChange: (selected: string[]) => void;
}>) {
  const [open, setOpen] = useState(false);
  const searchRef = useRef<HTMLInputElement>(null);
  const triggerRef = useRef<HTMLButtonElement>(null);
  const [query, setQuery] = useState('');
  const [activeIndex, setActiveIndex] = useState(0);
  const optionRefs = useRef<Array<HTMLButtonElement | null>>([]);
  useEffect(() => {
    if (open) {
      closeOpenDisclosures();
      setActiveIndex(0);
      searchRef.current?.focus();
    }
  }, [open]);
  const root = useRef<HTMLDivElement>(null);

  useEffect(() => {
    if (!open) return;
    const onPointer = (event: MouseEvent) => {
      if (!root.current?.contains(event.target as Node)) setOpen(false);
    };
    const onKey = (event: KeyboardEvent) => {
      if (event.key !== 'Escape') return;
      setOpen(false);
      // Escape is a dismissal, not a jump to the top of the page: focus goes back to the trigger.
      triggerRef.current?.focus();
    };
    document.addEventListener('mousedown', onPointer);
    document.addEventListener('keydown', onKey);
    return () => {
      document.removeEventListener('mousedown', onPointer);
      document.removeEventListener('keydown', onKey);
    };
  }, [open]);

  const filtered = topics.filter((topic) => {
    const needle = query.toLowerCase();
    return topic.label.toLowerCase().includes(needle) || topic.topic.toLowerCase().includes(needle);
  });

  useEffect(() => {
    setActiveIndex((current) => {
      if (filtered.length === 0) return 0;
      return Math.min(current, filtered.length - 1);
    });
  }, [filtered.length]);

  const focusOption = (index: number) => {
    if (filtered.length === 0) return;
    const next = ((index % filtered.length) + filtered.length) % filtered.length;
    setActiveIndex(next);
    optionRefs.current[next]?.focus();
  };

  const onListKeyDown = (event: React.KeyboardEvent<HTMLDivElement>) => {
    if (filtered.length === 0) return;
    const target = event.target as HTMLElement;
    const rawIndex = target.dataset.optionIndex;
    const from = rawIndex === undefined ? activeIndex : Number(rawIndex);
    let next: number | null = null;
    if (event.key === 'ArrowDown') next = from + 1;
    else if (event.key === 'ArrowUp') next = from - 1;
    else if (event.key === 'Home') next = 0;
    else if (event.key === 'End') next = filtered.length - 1;
    if (next === null) return;
    event.preventDefault();
    focusOption(next);
  };

  const toggle = (topic: string) => {
    onChange(selected.includes(topic) ? selected.filter((value) => value !== topic) : [...selected, topic]);
  };
  const selectedTopic = selected.length === 1 ? topics.find((topic) => topic.topic === selected[0]) : undefined;
  const selectedLabel = selected.length === 1 ? (selectedTopic?.label ?? selected[0]) : null;
  let selectedValue: ReactNode = 'All topics';
  if (selected.length === 1) {
    selectedValue = (
      <>
        <span className="ajm-topic-picker__label">{selectedLabel}</span>
        {selectedLabel !== selected[0] ? (
          <span className="ajm-topic-picker__path ajm-mono">{selected[0]}</span>
        ) : null}
      </>
    );
  } else if (selected.length > 1) {
    selectedValue = `${selected.length} selected`;
  }

  return (
    <div className="ajm-topic-picker ajm-field ajm-field--inline" ref={root}>
      {/* The label sits above the control like every other field in the row; the button's
          accessible name is the label plus the current value, so a screen reader still hears
          "Topics, All topics" rather than only the value. */}
      <span className="ajm-field__label" id="ajm-topics-label">Topics</span>
      <button
        ref={triggerRef}
        type="button"
        className={`ajm-field--button ${open ? 'ajm-field--open' : ''}`}
        aria-expanded={open}
        aria-haspopup="dialog"
        aria-controls="ajm-topics-popover"
        aria-labelledby="ajm-topics-label ajm-topics-value"
        title={selected.length === 1 ? selected[0] : undefined}
        onClick={() => setOpen((value) => !value)}
      >
        <span className="ajm-field__value" id="ajm-topics-value">
          {selectedValue}
        </span>
        <ChevronDown size={14} className="ajm-chevron" aria-hidden />
      </button>
      {open ? (
        <fieldset className="ajm-popover" id="ajm-topics-popover" role="dialog" aria-label="Topics">
          <div className="ajm-popover__search">
            <Search size={14} aria-hidden />
            <input
              ref={searchRef}
              type="search"
              // The placeholder is not a label: it disappears on the first keystroke and AT does
              // not read it as a name.
              aria-label="Filter topics"
              placeholder="Filter topics…"
              value={query}
              onChange={(event) => setQuery(event.target.value)}
              onKeyDown={(event) => {
                if (event.key === 'ArrowDown') {
                  event.preventDefault();
                  focusOption(0);
                } else if (event.key === 'ArrowUp') {
                  event.preventDefault();
                  focusOption(filtered.length - 1);
                }
              }}
            />
          </div>
          <button type="button" className="ajm-popover__option" onClick={() => onChange([])}>
            <span className="ajm-checkbox">{selected.length === 0 ? <Check size={13} /> : null}</span>
            <span className="ajm-popover__option-label">All topics</span>
          </button>
          {/* Only options are children of the listbox; the search field, "All topics" and the
              empty state are siblings. axe failed the old shape with aria-required-children on a
              listbox that also carried non-option children. */}
          <div
            className="ajm-popover__list"
            role="listbox"
            tabIndex={-1}
            aria-multiselectable="true"
            aria-labelledby="ajm-topics-label"
            onKeyDown={onListKeyDown}
          >
            {filtered.map((topic, index) => {
              const checked = selected.includes(topic.topic);
              return (
                <button
                  key={topic.topic}
                  ref={(node) => { optionRefs.current[index] = node; }}
                  type="button"
                  className={`ajm-popover__option ${checked ? 'ajm-popover__option--checked' : ''}`}
                  data-option-index={index}
                  tabIndex={index === activeIndex ? 0 : -1}
                  onFocus={() => setActiveIndex(index)}
                  onClick={() => toggle(topic.topic)}
                  role="option"
                  aria-selected={checked}
                >
                  <span className="ajm-checkbox">{checked ? <Check size={13} /> : null}</span>
                  <span className="ajm-popover__option-label">
                    <strong>{topic.label}</strong>
                    <small>{topic.topic}</small>
                  </span>
                </button>
              );
            })}
          </div>
          {filtered.length === 0 ? (
            <div className="ajm-popover__empty" role="status" aria-live="polite">No topics match.</div>
          ) : null}
        </fieldset>
      ) : null}
    </div>
  );
}
