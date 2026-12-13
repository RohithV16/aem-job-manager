import { useEffect, useRef, useState } from 'react';
import { BookmarkPlus, Check, Trash2 } from 'lucide-react';
import type { ViewDef } from '../lib/views';

/**
 * The view bar (F3.2, Gap #2): the three built-in presets, the views the team saved, and whatever
 * this browser still holds. A saved view is a filter preset, not a private object — the bar says
 * where each one lives, because "where did my view go" is a different question on another machine.
 */
export function ViewBar({
  views,
  activeId,
  canSave,
  onApply,
  onSave,
  onDelete,
}: {
  views: ViewDef[];
  activeId: string | null;
  /** False until meta (and with it the instance id) is known, or for a read-only viewer. */
  canSave: boolean;
  onApply: (view: ViewDef) => void;
  /**
   * Save the current filters. A returned string is the problem to show; a promise is an
   * asynchronous save (the shared store), resolved with the same problem-or-undefined contract.
   */
  onSave: (name: string) => string | undefined | Promise<string | undefined>;
  onDelete: (id: string) => void;
}) {
  const [naming, setNaming] = useState(false);
  const nameRef = useRef<HTMLInputElement>(null);
  const [name, setName] = useState('');
  const [error, setError] = useState<string | undefined>(undefined);
  const [busy, setBusy] = useState(false);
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
    setBusy(true);
    void result
      .then((problem) => {
        if (problem) {
          setError(problem);
          return;
        }
        close();
      })
      .finally(() => setBusy(false));
  };

  return (
    <section className="ajm-views" aria-label="Views">
      <div className="ajm-views__list" role="group" aria-label="Saved and built-in views">
        {views.map((view) => (
          <span key={view.id} className={`ajm-views__item${view.builtin ? '' : ' ajm-views__item--saved'}`}>
            {/* L6: one active view of several is a single-select group, not a set of independent
                toggles; "pressed" on one of three misreports it. `aria-current` names the one the
                list is showing. */}
            <button
              type="button"
              className={`ajm-views__button${activeId === view.id ? ' is-active' : ''}`}
              aria-current={activeId === view.id ? 'page' : undefined}
              title={view.description}
              data-view={view.id}
              data-view-kind={view.builtin ? 'builtin' : view.kind}
              onClick={() => onApply(view)}
            >
              {activeId === view.id ? <Check size={13} aria-hidden="true" /> : null}
              {view.name}
            </button>
            {/* Where the view lives, in the operator's words: a personal view is this browser only,
                a shared one is the whole instance. Screened from the button's accessible name so the
                control is still "Save view" / the view's name. */}
            {!view.builtin ? (
              <span className="ajm-muted ajm-views__where" aria-hidden="true">
                {view.kind === 'shared' ? 'shared' : 'this browser'}
              </span>
            ) : null}
            {!view.builtin ? (
              <button
                type="button"
                className="ajm-views__delete"
                aria-label={`Delete view ${view.name}`}
                title={`Delete view ${view.name}`}
                onClick={() => onDelete(view.id)}
              >
                <Trash2 size={12} aria-hidden="true" />
              </button>
            ) : null}
          </span>
        ))}
      </div>

      {naming ? (
        <form
          className="ajm-views__form"
          onSubmit={(event) => {
            event.preventDefault();
            if (!busy) submit();
          }}
        >
          <label className="ajm-sr-only" htmlFor="ajm-view-name">
            View name
          </label>
          <input
            id="ajm-view-name"
            ref={nameRef}
            type="text"
            maxLength={40}
            placeholder="Name this view"
            value={name}
            aria-invalid={Boolean(error)}
            aria-describedby={error ? 'ajm-view-error' : undefined}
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
            <span className="ajm-form__error" id="ajm-view-error" role="alert">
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
