import { useEffect, useId, useRef, useState } from 'react';
import { BookmarkPlus, Check, Trash2 } from 'lucide-react';
import { canDeleteView, type ViewDef } from '../lib/views';
import { MOTION_MS } from '../lib/motion';

/** Stable empty value, so retiring the marker does not re-render an idle bar. */
const NO_FRESH: ReadonlySet<string> = new Set<string>();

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
  onApply,
  onSave,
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
  onApply: (view: ViewDef) => void;
  /**
   * Save the current filters. A returned string is the problem to show; a promise is an
   * asynchronous save (the shared store), resolved with the same problem-or-undefined contract.
   */
  onSave?: (name: string) => string | undefined | Promise<string | undefined>;
  /** A promise, when the view lives on the server: the bar stays busy until it settles. */
  onDelete?: (id: string) => void | Promise<void>;
}>) {
  const [naming, setNaming] = useState(false);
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
    if (naming) nameRef.current?.focus();
  }, [naming]);

  const close = () => {
    setError(undefined);
    setName('');
    setNaming(false);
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

  const remove = (id: string) => {
    if (inFlight.current || !onDelete) return;
    inFlight.current = true;
    setDeleting(id);
    const done = () => {
      inFlight.current = false;
      setDeleting(null);
    };
    const result = onDelete(id);
    // A saved view is removed on the server, so the bar stays busy until it settles.
    if (result && typeof (result as Promise<void>).then === 'function') {
      void (result as Promise<void>).then(done).catch((cause: unknown) => {
        done();
        setError(cause instanceof Error ? cause.message : 'The view could not be deleted.');
      });
      return;
    }
    done();
  };

  return (
    <section className="ajm-views" aria-label="Views">
      <fieldset className="ajm-views__list" aria-label="Saved and built-in views">
        {views.map((view) => (
          <span
            key={view.id}
            className={`ajm-views__item${view.builtin ? '' : ' ajm-views__item--saved'}`}
            data-fresh={fresh.has(view.id) ? 'true' : undefined}
          >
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
              {view.name}
            </button>
            {/* Saved views live on the server and are shared with the whole instance. Screened
                from the button's accessible name so the control is still the view's name. */}
            {!view.builtin ? <span className="ajm-muted ajm-views__where">shared</span> : null}
            {manage && canDeleteView(view, { canSave, currentUserId, isAdmin }) ? (
              <button
                type="button"
                className="ajm-views__delete"
                aria-label={deleting === view.id ? `Deleting view ${view.name}` : `Delete view ${view.name}`}
                title={`Delete view ${view.name}`}
                disabled={busy || deleting !== null}
                onClick={() => remove(view.id)}
              >
                <Trash2 size={12} aria-hidden="true" />
              </button>
            ) : null}
          </span>
        ))}
      </fieldset>

      {!manage ? null : naming ? (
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
          <span className="ajm-muted">Saved views are shared with everyone on this instance.</span>
        </div>
      )}
    </section>
  );
}
