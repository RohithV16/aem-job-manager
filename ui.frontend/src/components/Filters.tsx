import { useEffect, useMemo, useRef, useState } from 'react';
import { Check, ChevronDown, Filter, Search, X } from 'lucide-react';
import type { Capabilities, StateFilter, Topic, Vendor } from '../api/types';
import { defaultFilters, type Filters, type Range } from '../lib/urlState';
import { JOB_STATES } from '../api/client';
import { stateLabel } from '../lib/format';
import { toggleState as toggle } from '../lib/filters';

/** Raw Sling states under the FAILED bucket; sent as `state=GIVEN_UP` / `state=DROPPED`. */
const RAW_STATES = ['GIVEN_UP', 'DROPPED'] as const;

export function FiltersBar({
  filters,
  onChange,
  topics,
  vendors,
  capabilities,
}: {
  filters: Filters;
  onChange: (filters: Filters) => void;
  topics: Topic[];
  vendors: Vendor[];
  capabilities: Capabilities;
}) {
  const vendorId = filters.scope.startsWith('vendor:') ? filters.scope.slice('vendor:'.length) : undefined;
  const visibleTopics = useMemo(
    () => (vendorId ? topics.filter((topic) => topic.vendorId === vendorId) : topics),
    [topics, vendorId],
  );

  const set = (patch: Partial<Filters>) => onChange({ ...filters, ...patch });

  /**
   * The search box is debounced: every keystroke used to fire `/list.model.json`, so typing a
   * topic name issued a request per character. The input keeps its own draft, and the filter is
   * committed once 300 ms pass without a keystroke. Filter changes that arrive from elsewhere (a
   * saved view, Clear filters) win over the draft.
   */
  const [draft, setDraft] = useState(filters.q);
  const committed = useRef(filters.q);
  const latest = useRef({ filters, onChange });
  latest.current = { filters, onChange };
  useEffect(() => {
    if (filters.q === committed.current) return;
    committed.current = filters.q;
    setDraft(filters.q);
  }, [filters.q]);
  useEffect(() => {
    if (draft === committed.current) return undefined;
    const timer = window.setTimeout(() => {
      committed.current = draft;
      latest.current.onChange({ ...latest.current.filters, q: draft });
    }, 300);
    return () => window.clearTimeout(timer);
  }, [draft]);

  const toggleState = (state: StateFilter) => {
    set({ states: toggle(filters.states, state) });
  };

  return (
    <section className="ajm-filters" aria-label="Filters">
      <div className="ajm-filters__row">
        <label className="ajm-field ajm-field--inline">
          <span className="ajm-field__label">
            <Filter size={14} /> Scope
          </span>
          <select
            value={filters.scope}
            onChange={(event) => {
              const scope = event.target.value;
              // `vendor:<id>` and the `vendor` parameter are one fact; keep the pair in step so a
              // saved view cannot restore a scope whose vendor filter points at another vendor.
              set({
                scope,
                topics: [],
                vendor: scope.startsWith('vendor:') ? scope.slice('vendor:'.length) : '',
                site: '',
              });
            }}
          >
            <option value="custom">Application jobs</option>
            <option value="ootb">Platform jobs</option>
            <option value="all">All jobs</option>
            {vendors.map((vendor) => (
              <option key={vendor.id} value={`vendor:${vendor.id}`}>
                Vendor · {vendor.name}
              </option>
            ))}
          </select>
        </label>

        <TopicPicker
          topics={visibleTopics}
          selected={filters.topics}
          onChange={(selected) => set({ topics: selected })}
        />

        <label className="ajm-field ajm-field--search">
          <span className="ajm-field__label">Search</span>
          <Search size={15} className="ajm-field__icon" />
          <input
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
              <X size={14} />
            </button>
          ) : null}
        </label>

        <label className="ajm-field ajm-field--inline">
          <span className="ajm-field__label">Window</span>
          <select value={filters.range} onChange={(event) => set({ range: event.target.value as Range })}>
            <option value="1h">Last hour</option>
            <option value="6h">Last 6 hours</option>
            <option value="24h">Last 24 hours</option>
            <option value="7d">Last 7 days</option>
            <option value="all">All retained</option>
          </select>
        </label>

        <label className="ajm-field ajm-field--inline">
          <span className="ajm-field__label">Sort</span>
          <select value={`${filters.sort}:${filters.order}`} onChange={(event) => {
            const [sort, order] = event.target.value.split(':');
            set({ sort, order: order as 'asc' | 'desc' });
          }}>
            <option value="created:desc">Newest first</option>
            <option value="created:asc">Oldest first</option>
            <option value="duration:desc">Longest first</option>
            <option value="state:asc">State</option>
            <option value="topic:asc">Topic</option>
          </select>
        </label>
      </div>

      <div className="ajm-filters__row ajm-filters__row--chips">
        {/* This row is the console's only state control (the KPI strip reports, it no longer
            filters), so it names itself, names its clear, and explains its raw sub-states in
            visible text instead of a `title` only a mouse can reach. */}
        <div className="ajm-status-filter">
          <div className="ajm-chipset" role="group" aria-labelledby="ajm-status-legend">
            {/* One visible legend for the whole row: an aria-only group name left the chips reading
                as an unlabelled tab strip next to fields that all carry a label. */}
            <span className="ajm-chipset__legend ajm-field__label" id="ajm-status-legend">Status</span>
            {/* `All` is the clear, and the only chip that clears. Its accessible name says what it
                clears; its click empties the state set and touches no other filter. */}
            <button
              type="button"
              className={`ajm-chip ${filters.states.length === 0 ? 'ajm-chip--active' : ''}`}
              aria-pressed={filters.states.length === 0}
              aria-label="All states (clears the status filter)"
              onClick={() => set({ states: [] })}
            >
              All
            </button>
            {JOB_STATES.map((state) => (
              <button
                key={state}
                type="button"
                className={`ajm-chip ${filters.states.includes(state) ? 'ajm-chip--active' : ''}`}
                aria-pressed={filters.states.includes(state)}
                onClick={() => toggleState(state)}
              >
                <span className={`ajm-dot ajm-dot--${state.toLowerCase()}`} aria-hidden="true" />
                {stateLabel(state)}
              </button>
            ))}
            {/* Given up and Dropped are not two more peers of Active/Queued: they narrow FAILED by
                raw Sling state, so they sit in their own named group under a visible family label.
                Each chip keeps a self-describing name and points at the hint below. */}
            <div className="ajm-chipset__family" role="group" aria-labelledby="ajm-status-family">
              <span className="ajm-chipset__family-label ajm-field__label" id="ajm-status-family">Failed family</span>
              {RAW_STATES.map((state) => (
                <button
                  key={state}
                  type="button"
                  className={`ajm-chip ajm-chip--raw ${filters.states.includes(state) ? 'ajm-chip--active' : ''}`}
                  aria-pressed={filters.states.includes(state)}
                  aria-label={`Filter by the raw Sling state ${stateLabel(state)}`}
                  aria-describedby="ajm-status-hint"
                  onClick={() => toggleState(state)}
                >
                  {stateLabel(state)}
                </button>
              ))}
            </div>
          </div>
          {/* The explanation that used to hide in a `title`: visible, one line, and reachable by
              keyboard and screen reader through the chips' aria-describedby. */}
          <p className="ajm-chipset__hint ajm-hint" id="ajm-status-hint">
            Given up and Dropped narrow the Failed bucket by raw Sling state.
          </p>
        </div>
        <div className="ajm-filters__meta">
          {/* The matching total is printed by the KPI strip and the table footer; repeating it here
              made three different "133"s on one screen. Only the state-filter count, which neither
              of those shows, stays. */}
          {filters.states.length > 0 ? (
            <span>
              {filters.states.length} state filter{filters.states.length === 1 ? '' : 's'} applied
            </span>
          ) : null}
          {/* Every branch is a boolean: a bare length here renders the number 0 into the page. */}
          {(filters.states.length > 0 || filters.topics.length > 0 || filters.q !== '' || filters.scope !== 'custom' || filters.range !== '24h') && (
            <button
              type="button"
              className="ajm-link"
              onClick={() => {
                // Reset the draft as well: when the committed `q` is already empty, the sync effect
                // sees no change and a pending debounce would re-apply the typed text on top of the
                // pristine filters 300 ms later.
                committed.current = defaultFilters.q;
                setDraft(defaultFilters.q);
                onChange({ ...defaultFilters });
              }}
            >
              Clear filters
            </button>
          )}
          {!capabilities.writable ? (
            // M4: a frozen console is not a role problem. Read-only mode is ON by default, so an
            // administrator sees exactly this state; telling them their role is read-only sends
            // them to the wrong place. 'role' language is kept for an actual insufficient role.
            <span className="ajm-readonly">Writes are off (read-only mode)</span>
          ) : !capabilities.canStop && !capabilities.canRetry ? (
            <span className="ajm-readonly">Your role is read-only</span>
          ) : null}
        </div>
      </div>
    </section>
  );
}

function TopicPicker({
  topics,
  selected,
  onChange,
}: {
  topics: Topic[];
  selected: string[];
  onChange: (selected: string[]) => void;
}) {
  const [open, setOpen] = useState(false);
  const searchRef = useRef<HTMLInputElement>(null);
  const triggerRef = useRef<HTMLButtonElement>(null);
  const [query, setQuery] = useState('');
  useEffect(() => {
    if (open) searchRef.current?.focus();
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

  const toggle = (topic: string) => {
    onChange(selected.includes(topic) ? selected.filter((value) => value !== topic) : [...selected, topic]);
  };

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
        aria-haspopup="listbox"
        aria-labelledby="ajm-topics-label ajm-topics-value"
        onClick={() => setOpen((value) => !value)}
      >
        <span className="ajm-field__value" id="ajm-topics-value">
          {selected.length === 0 ? 'All topics' : selected.length === 1 ? topics.find((topic) => topic.topic === selected[0])?.label ?? selected[0] : `${selected.length} selected`}
        </span>
        <ChevronDown size={14} className="ajm-chevron" aria-hidden />
      </button>
      {open ? (
        <div className="ajm-popover" role="group" aria-label="Topics">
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
            />
          </div>
          <button type="button" className="ajm-popover__option" onClick={() => onChange([])}>
            <span className="ajm-checkbox">{selected.length === 0 ? <Check size={13} /> : null}</span>
            All topics
          </button>
          {/* Only options are children of the listbox; the search field and "All topics" are
              siblings. axe failed the old shape with aria-required-children on a listbox full of
              DIVs and BUTTONs. */}
          <div className="ajm-popover__list" role="listbox" aria-multiselectable="true" aria-labelledby="ajm-topics-label">
            {filtered.length === 0 ? <div className="ajm-popover__empty">No topics match.</div> : null}
            {filtered.map((topic) => {
              const checked = selected.includes(topic.topic);
              return (
                <button
                  key={topic.topic}
                  type="button"
                  className={`ajm-popover__option ${checked ? 'ajm-popover__option--checked' : ''}`}
                  onClick={() => toggle(topic.topic)}
                  role="option"
                  aria-selected={checked}
                >
                  <span className="ajm-checkbox">{checked ? <Check size={13} /> : null}</span>
                  <span>
                    <strong>{topic.label}</strong>
                    <small>{topic.topic}</small>
                  </span>
                </button>
              );
            })}
          </div>
        </div>
      ) : null}
    </div>
  );
}
