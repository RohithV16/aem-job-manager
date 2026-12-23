import { useEffect, useId, useRef, useState } from 'react';
import { BookmarkPlus, Check, Pencil, Search, Trash2, X } from 'lucide-react';
import { canDeleteView, canEditView, type ViewDef } from '../lib/views';
import { MOTION_MS } from '../lib/motion';
import { ConfirmDialog } from './ConfirmDialog';

/** Stable empty value, so retiring the marker does not re-render an idle bar. */
const NO_FRESH: ReadonlySet<string> = new Set<string>();
/** Show the inline search once the list grows past one screen of presets/views. */
const SEARCH_THRESHOLD = 6;

/**
 * The view bar (F3.2, Gap #2): the three built-in presets and the views the team saved.
 * A saved view is a filter preset shared with everyone on the instance.
 */
export function ViewBar({
  views,
  activeId,
  canSave,
  currentUserId,
  isAdmin = false,
  manage = true,
  variant = 'menu',
  onApply,
  onSave,
  onEdit,
  onDelete,
}: Readonly<{
  views: ViewDef[];
  activeId: string | null;
  /** False until meta (and with it the instance id) is known, or for a read-only viewer. */
  canSave: boolean;
  /** The caller, so another operator's shared view is not offered a Delete it would be refused. */
  currentUserId?: string | null;
  /** The administrator signal this console uses (`capabilities.canViewAudit`). */
  isAdmin?: boolean;
  /**
   * Admin is the single management home for saved views; summary surfaces (the topbar menu) pass
   * false so they apply views without offering a second Save/Delete form.
   */
  manage?: boolean;
  /** The compact topbar menu or the taller Admin panel, which also names each view's creator. */
  variant?: 'menu' | 'panel';
  onApply: (view: ViewDef) => void;
  /**
   * Save the current filters. A returned string is the problem to show; a promise is an
   * asynchronous save (the shared store), resolved with the same problem-or-undefined contract.
   */
  onSave?: (name: string) => string | undefined | Promise<string | undefined>;
  /**
   * Rename an existing saved view and optionally replace its stored filters with the current
   * filters. Same problem-or-undefined contract as saving a new view.
   */
  onEdit?: (
    id: string,
    name: string,
    replaceFilters: boolean,
  ) => string | undefined | Promise<string | undefined>;
  /** A promise, when the view lives on the server: the bar stays busy until it settles. */
  onDelete?: (id: string) => void | Promise<void>;
}>) {
  const [naming, setNaming] = useState(false);
  const [editing, setEditing] = useState<ViewDef | null>(null);
  const [editName, setEditName] = useState('');
  const [replaceFilters, setReplaceFilters] = useState(false);
  const [query, setQuery] = useState('');
  // Two bars can be mounted at once (Topbar dropdown + Admin card): the name input's id must
  // be unique per mount or the label association and error pointer cross between them.
  const inputId = useId();
  const nameRef = useRef<HTMLInputElement>(null);
  const [name, setName] = useState('');
  const [error, setError] = useState<string | undefined>(undefined);
  const [busy, setBusy] = useState(false);
  /** A double click must not save or delete twice: the ref is the guard the render has not caught up with. */
  const inFlight = useRef(false);
  const [deleting, setDeleting] = useState<string | null>(null);
  /** The shared view awaiting confirmation; a team-wide delete is not a one-click action. */
  const [pendingDelete, setPendingDelete] = useState<ViewDef | null>(null);
  const sectionRef = useRef<HTMLElement>(null);
  /**
   * Motion: a view that has just been saved announces itself with a one-shot tint instead of a FLIP
   * reorder — rows in a bar must not jump under the pointer. `data-fresh` marks *added* views only,
   * in the same render they appear: not on first paint (the bar's own contents are not news), not
   * for a rename or a filter overwrite (same id), and never for a built-in preset.
   */
  const knownIds = useRef<Set<string> | null>(null);
  const freshTimer = useRef<number | null>(null);
  const [fresh, setFresh] = useState<ReadonlySet<string>>(NO_FRESH);

  useEffect(() => {
    const ids = new Set(views.map((view) => view.id));
    const before = knownIds.current;
    knownIds.current = ids;
    if (!before) return;

    // Data, not motion: written at every motion level, because "this one is new" is worth knowing
    // whether or not the tint is allowed to move.
    const added = views.filter((view) => !view.builtin && !before.has(view.id)).map((view) => view.id);
    if (!added.length) return;
    if (freshTimer.current !== null) window.clearTimeout(freshTimer.current);
    setFresh(new Set(added));
    freshTimer.current = window.setTimeout(() => {
      setFresh(NO_FRESH);
      freshTimer.current = null;
    }, MOTION_MS.flash);
  }, [views]);

  // Unmounting mid-tint must not leave a timer pointing at a dead component.
  useEffect(() => () => {
    if (freshTimer.current !== null) window.clearTimeout(freshTimer.current);
    freshTimer.current = null;
  }, []);

  // Focus when the form is revealed by the user, not on first paint.
  useEffect(() => {
    if (naming || editing) nameRef.current?.focus();
  }, [naming, editing]);

  const close = () => {
    setError(undefined);
    setName('');
    setNaming(false);
  };

  const closeEdit = () => {
    setError(undefined);
    setEditName('');
    setReplaceFilters(false);
    setEditing(null);
  };

  const startEdit = (view: ViewDef) => {
    if (inFlight.current) return;
    setError(undefined);
    setName('');
    setNaming(false);
    setEditName(view.name);
    setReplaceFilters(false);
    setEditing(view);
  };

  const submit = () => {
    if (inFlight.current || !onSave) return;
    const result = onSave(name);
    if (typeof result === 'string') {
      setError(result);
      return;
    }
    if (result === undefined) {
      close();
      return;
    }
    // The server round trip: keep the form open (and the typed name) until it answers, then show the
    // refusal beside the input rather than closing on a save that did not happen.
    inFlight.current = true;
    setBusy(true);
    void result
      .then((problem) => {
        if (problem) {
          setError(problem);
          return;
        }
        close();
      })
      .catch((cause: unknown) => {
        setError(cause instanceof Error ? cause.message : 'The view could not be saved.');
      })
      .finally(() => {
        inFlight.current = false;
        setBusy(false);
      });
  };

  const submitEdit = () => {
    if (inFlight.current || !onEdit || !editing) return;
    const result = onEdit(editing.id, editName, replaceFilters);
    if (typeof result === 'string') {
      setError(result);
      return;
    }
    if (result === undefined) {
      closeEdit();
      return;
    }
    inFlight.current = true;
    setBusy(true);
    void result
      .then((problem) => {
        if (problem) {
          setError(problem);
          return;
        }
        closeEdit();
      })
      .catch((cause: unknown) => {
        setError(cause instanceof Error ? cause.message : 'The view could not be saved.');
      })
      .finally(() => {
        inFlight.current = false;
        setBusy(false);
      });
  };

  const remove = (id: string) => {
    if (inFlight.current || !onDelete) return;
    inFlight.current = true;
    setDeleting(id);
    const settled = () => {
      inFlight.current = false;
      setDeleting(null);
    };
    const done = () => {
      settled();
      setPendingDelete(null);
      setError(undefined);
      // The delete trigger disappears with the row; land focus on the next sensible control
      // instead of letting it fall to <body>.
      window.setTimeout(() => {
        sectionRef.current?.querySelector<HTMLElement>('.ajm-views__button')?.focus();
      }, 0);
    };
    const result = onDelete(id);
    // A saved view is removed on the server, so the bar stays busy until it settles.
    if (result && typeof (result as Promise<void>).then === 'function') {
      void (result as Promise<void>).then(done).catch((cause: unknown) => {
        // Keep the confirmation open with the refusal: a failed team-wide delete must not look
        // like it succeeded just because the dialog closed.
        settled();
        setError(cause instanceof Error ? cause.message : 'The view could not be deleted.');
      });
      return;
    }
    done();
  };

  const normalizedQuery = query.trim().toLowerCase();
  const matchesQuery = (view: ViewDef) => !normalizedQuery
    || [view.name, view.description, view.createdBy ?? '']
      .join(' ')
      .toLowerCase()
      .includes(normalizedQuery);
  const builtinViews = views.filter((view) => view.builtin && matchesQuery(view));
  const sharedViews = views.filter((view) => !view.builtin && matchesQuery(view));
  const hasMatches = builtinViews.length > 0 || sharedViews.length > 0;
  const showSearch = views.length > SEARCH_THRESHOLD || query.length > 0;

  const renderView = (view: ViewDef) => {
    const caller = { canSave, currentUserId, isAdmin };
    const editable = canEditView(view, caller);
    const deletable = canDeleteView(view, caller);
    // An administrator can see the management controls while writes are off, disabled and
    // explained, instead of assuming saved views cannot be changed at all.
    const writeBlocked = isAdmin && !canSave && !view.builtin;
    const showManagement = manage && (editable || deletable || writeBlocked);
    const actionDisabled = writeBlocked || busy || deleting !== null || editing !== null;
    return (
      <li
        key={view.id}
        className={`ajm-views__item${view.builtin ? '' : ' ajm-views__item--saved'}`}
        data-fresh={fresh.has(view.id) ? 'true' : undefined}
      >
        <div className="ajm-views__row-main">
          {/* L6: one active view of several is a single-select group, not a set of independent
              toggles; "pressed" on one of three misreports it. `aria-current` names the one the
              list is showing. */}
          <button
            type="button"
            className={`ajm-views__button${activeId === view.id ? ' is-active' : ''}`}
            aria-current={activeId === view.id ? 'page' : undefined}
            title={view.description}
            data-view={view.id}
            data-view-kind={view.builtin ? 'builtin' : 'shared'}
            onClick={() => onApply(view)}
          >
            {activeId === view.id ? <Check size={13} aria-hidden="true" /> : null}
            <span className="ajm-views__name">{view.name}</span>
          </button>
          {variant === 'panel' && !view.builtin ? (
            <span className="ajm-views__meta">
              {view.createdBy ? `saved by ${view.createdBy}` : 'shared with the team'}
            </span>
          ) : null}
        </div>
        {showManagement ? (
          <span className="ajm-views__row-actions">
            <button
              type="button"
              className="ajm-views__edit"
              aria-label={`Edit view ${view.name}`}
              title={writeBlocked ? 'Enable writes to edit this view' : `Edit view ${view.name}`}
              disabled={actionDisabled || !onEdit}
              onClick={() => startEdit(view)}
            >
              <Pencil size={12} aria-hidden="true" />
            </button>
            <button
              type="button"
              className="ajm-views__delete"
              aria-label={deleting === view.id ? `Deleting view ${view.name}` : `Delete view ${view.name}`}
              title={writeBlocked ? 'Enable writes to delete this view' : `Delete view ${view.name}`}
              disabled={actionDisabled || !onDelete}
              onClick={() => {
                setError(undefined);
                setPendingDelete(view);
              }}
            >
              <Trash2 size={12} aria-hidden="true" />
            </button>
          </span>
        ) : null}
      </li>
    );
  };

  return (
    <section ref={sectionRef} className={`ajm-views ajm-views--${variant}`} aria-label="Views">
      {showSearch ? (
        <div className="ajm-views__search">
          <Search size={14} aria-hidden="true" />
          <input
            type="search"
            value={query}
            placeholder="Search views"
            aria-label="Search views"
            onChange={(event) => setQuery(event.target.value)}
          />
          {query ? (
            <button
              type="button"
              className="ajm-views__search-clear"
              aria-label="Clear view search"
              onClick={() => setQuery('')}
            >
              <X size={12} aria-hidden="true" />
            </button>
          ) : null}
        </div>
      ) : null}

      <div className="ajm-views__scroll">
        {builtinViews.length > 0 ? (
          <div className="ajm-views__group">
            <h3 className="ajm-views__group-title">Built-in</h3>
            <ul className="ajm-views__list" aria-label="Built-in views">
              {builtinViews.map(renderView)}
            </ul>
          </div>
        ) : null}
        {sharedViews.length > 0 ? (
          <div className="ajm-views__group">
            {/* Lowercase in the DOM, capitalized by the label style; section grouping replaces the
                repeated "shared" word that used to sit beside every saved view. */}
            <h3 className="ajm-views__group-title">shared</h3>
            <ul className="ajm-views__list" aria-label="Shared views">
              {sharedViews.map(renderView)}
            </ul>
          </div>
        ) : null}
        {!hasMatches ? (
          <p className="ajm-muted ajm-views__empty">No views match “{query.trim()}”.</p>
        ) : null}
      </div>

      {!manage ? null : editing ? (
        <form
          className="ajm-views__form ajm-views__form--edit"
          onSubmit={(event) => {
            event.preventDefault();
            if (!busy) submitEdit();
          }}
        >
          <label className="ajm-sr-only" htmlFor={`${inputId}-edit`}>
            Edit view name
          </label>
          <input
            id={`${inputId}-edit`}
            ref={nameRef}
            type="text"
            maxLength={40}
            placeholder="View name"
            value={editName}
            aria-invalid={Boolean(error)}
            aria-describedby={error ? `${inputId}-edit-error` : undefined}
            onChange={(event) => {
              setEditName(event.target.value);
              setError(undefined);
            }}
            onKeyDown={(event) => {
              if (event.key === 'Escape') {
                event.stopPropagation();
                closeEdit();
              }
            }}
          />
          <label className="ajm-views__check">
            <input
              type="checkbox"
              checked={replaceFilters}
              disabled={busy}
              onChange={(event) => setReplaceFilters(event.target.checked)}
            />
            Replace filters with the current filters
          </label>
          <button type="submit" className="ajm-button ajm-button--primary"
            disabled={!editName.trim() || busy}>
            {busy ? 'Saving…' : 'Save changes'}
          </button>
          <button
            type="button"
            className="ajm-button ajm-button--ghost"
            disabled={busy}
            onClick={closeEdit}
          >
            Cancel
          </button>
          {error ? (
            <span className="ajm-form__error" id={`${inputId}-edit-error`} role="alert">
              {error}
            </span>
          ) : null}
        </form>
      ) : naming ? (
        <form
          className="ajm-views__form"
          onSubmit={(event) => {
            event.preventDefault();
            if (!busy) submit();
          }}
        >
          <label className="ajm-sr-only" htmlFor={inputId}>
            View name
          </label>
          <input
            id={inputId}
            ref={nameRef}
            type="text"
            maxLength={40}
            placeholder="Name this view"
            value={name}
            aria-invalid={Boolean(error)}
            aria-describedby={error ? `${inputId}-error` : undefined}
            onChange={(event) => {
              setName(event.target.value);
              setError(undefined);
            }}
            onKeyDown={(event) => {
              if (event.key === 'Escape') {
                event.stopPropagation();
                setNaming(false);
                setError(undefined);
              }
            }}
          />
          <button type="submit" className="ajm-button ajm-button--primary"
            disabled={!name.trim() || busy}>
            {busy ? 'Saving…' : 'Save'}
          </button>
          <button
            type="button"
            className="ajm-button ajm-button--ghost"
            disabled={busy}
            onClick={() => {
              setNaming(false);
              setError(undefined);
            }}
          >
            Cancel
          </button>
          {error ? (
            <span className="ajm-form__error" id={`${inputId}-error`} role="alert">
              {error}
            </span>
          ) : null}
        </form>
      ) : (
        <div className="ajm-views__actions">
          <button
            type="button"
            className="ajm-button ajm-button--ghost"
            disabled={!canSave}
            onClick={() => {
              setNaming(true);
              setError(undefined);
            }}
          >
            <BookmarkPlus size={14} aria-hidden="true" /> Save view
          </button>
          <span className="ajm-muted">
            {!canSave && isAdmin
              ? 'Writes are off (read-only mode). Enable writes to create, edit or remove saved views.'
              : !canSave
                ? 'Saved views are managed by an administrator with effective write mode.'
                : 'Saved views are shared with everyone on this instance.'}
          </span>
        </div>
      )}
      <ConfirmDialog
        open={pendingDelete !== null}
        title={pendingDelete ? `Delete shared view “${pendingDelete.name}”?` : ''}
        description="This removes the view for everyone on this instance and cannot be undone."
        confirmLabel="Delete view"
        tone="danger"
        reason=""
        onReason={() => undefined}
        requireReason={false}
        busy={pendingDelete !== null && deleting === pendingDelete.id}
        error={pendingDelete ? error : undefined}
        onCancel={() => {
          setError(undefined);
          setPendingDelete(null);
        }}
        onConfirm={() => {
          if (pendingDelete) remove(pendingDelete.id);
        }}
      />
    </section>
  );
}
