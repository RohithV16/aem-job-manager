import { useEffect, useRef, useState } from 'react';
import { BookmarkPlus, Check, Trash2 } from 'lucide-react';
import type { ViewDef } from '../lib/views';

/**
 * The view bar (F3.2): the three built-in presets plus whatever the operator has
 * saved in this browser. A saved view is a filter preset, not a server object —
 * the copy says so, because "where did my view go" is a different question on
 * another machine.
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
  /** False until meta (and with it the instance id) is known. */
  canSave: boolean;
  onApply: (view: ViewDef) => void;
  onSave: (name: string) => string | undefined;
  onDelete: (id: string) => void;
}) {
  const [naming, setNaming] = useState(false);
  const nameRef = useRef<HTMLInputElement>(null);
  const [name, setName] = useState('');
  const [error, setError] = useState<string | undefined>(undefined);
  // Focus when the form is revealed by the user, not on first paint.
  useEffect(() => {
    if (naming) nameRef.current?.focus();
  }, [naming]);

  const submit = () => {
    const problem = onSave(name);
    if (problem) {
      setError(problem);
      return;
    }
    setError(undefined);
    setName('');
    setNaming(false);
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
              onClick={() => onApply(view)}
            >
              {activeId === view.id ? <Check size={13} aria-hidden="true" /> : null}
              {view.name}
            </button>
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
            submit();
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
          <button type="submit" className="ajm-button ajm-button--primary" disabled={!name.trim()}>
            Save
          </button>
          <button
            type="button"
            className="ajm-button ajm-button--ghost"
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
          <span className="ajm-muted">Saved views live in this browser.</span>
        </div>
      )}
    </section>
  );
}
