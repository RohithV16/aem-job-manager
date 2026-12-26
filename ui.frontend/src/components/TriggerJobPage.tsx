import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import type { ReactNode } from 'react';
import { Play, Plus, Trash2, X } from 'lucide-react';
import type { Meta } from '../api/types';
import {
  ApiError, fetchTriggerTemplate, fetchTriggerTemplateByTopic, newRequestId, type TemplateEntry,
  type TriggerTemplate,
} from '../api/client';
import { useTriggerJob } from '../hooks';
import { shortId } from '../lib/format';

type Notify = (tone: 'success' | 'error' | 'info' | 'warning', title: string, detail?: string) => void;
type ParamType = 'string' | 'number' | 'boolean';

interface ParamRow {
  uid: number;
  key: string;
  type: ParamType;
  value: string;
  fromTemplate: boolean;
  /** The template key this row came in under, so a rename can remove the original server-side. */
  originalKey?: string | null;
  redacted: boolean;
  /** Server display value was truncated (>4000 chars); editing would persist the cut string. */
  truncated: boolean;
  /** Template rows start clean; any edit makes the row part of the submitted overrides. */
  dirty: boolean;
}

const PLATFORM_PREFIXES = ['event.job.', 'slingevent:', 'sling:', 'jcr:', 'rep:'];

let nextUid = 1;

function rowType(entry: TemplateEntry): ParamType {
  return entry.valueType === 'number' || entry.valueType === 'boolean' ? entry.valueType : 'string';
}

function templateRow(entry: TemplateEntry): ParamRow {
  return {
    uid: nextUid++,
    key: entry.key,
    type: rowType(entry),
    value: entry.redacted ? '' : entry.value,
    fromTemplate: true,
    originalKey: entry.key,
    redacted: entry.redacted,
    truncated: entry.truncated,
    dirty: false,
  };
}

function blankRow(): ParamRow {
  return {
    uid: nextUid++, key: '', type: 'string', value: '', fromTemplate: false,
    originalKey: null, redacted: false, truncated: false, dirty: true,
  };
}

function triggerRefusal(meta: Meta): string | null {
  const capabilities = meta.capabilities;
  const permitted = (capabilities.role === 'operator' || capabilities.role === 'admin')
    && capabilities.writable === true;
  if (permitted) return null;
  if (capabilities.writable === false) {
    return 'The console is in read-only mode, so a job cannot be triggered here.';
  }
  return 'Triggering a job requires the operator role.';
}

function templateLoadHint(error: unknown): string {
  if (error instanceof ApiError && error.code === 'NO_SUCCESSFUL_JOB') {
    return 'No successful job on this topic yet — enter parameters manually.';
  }
  if (error instanceof Error) return error.message;
  return 'Last successful job could not be loaded.';
}

function submissionParamValue(row: Readonly<ParamRow>): string | number | boolean {
  if (row.type === 'number') return Number(row.value);
  if (row.type === 'boolean') return row.value === 'true';
  return row.value;
}

/**
 * The Trigger dashboard (#13): a standalone page pinned in the sidebar like Jobs — never a
 * panel inside a job's detail view. Pick a catalog topic, type parameters (or prefill them
 * from an existing job's template), submit with a reason, and one job fires immediately.
 * There is deliberately no date/time anywhere in this flow.
 */
export function TriggerJobPage({
  meta,
  notify,
  templateJobId,
  onOpenJob,
}: Readonly<{
  meta: Meta;
  notify: Notify;
  /** A job handed over from its detail page ("Trigger new job with same params"). */
  templateJobId?: string | null;
  onOpenJob: (jobId: string) => void;
}>) {
  const capabilities = meta.capabilities;
  const permitted = (capabilities.role === 'operator' || capabilities.role === 'admin')
    && capabilities.writable === true;
  const refusal = triggerRefusal(meta);

  const topics = useMemo(() => {
    const prefixes = capabilities.topicPrefixes;
    const visible = prefixes == null
      ? meta.topics
      : meta.topics.filter((topic) => prefixes.some((prefix) => topic.topic.startsWith(prefix)));
    return [...visible].sort((a, b) => a.label.localeCompare(b.label));
  }, [capabilities.topicPrefixes, meta.topics]);

  const [topic, setTopic] = useState('');
  const [rows, setRows] = useState<ParamRow[]>([]);
  const [loadedTemplateId, setLoadedTemplateId] = useState<string | null>(null);
  const [templateOmitted, setTemplateOmitted] = useState(false);
  const [removedKeys, setRemovedKeys] = useState<string[]>([]);
  const [templateInput, setTemplateInput] = useState('');
  const [templateBusy, setTemplateBusy] = useState(false);
  const [reason, setReason] = useState('');
  const [submitError, setSubmitError] = useState<string | undefined>(undefined);
  const [prefillHint, setPrefillHint] = useState<string | null>(null);
  const [pendingPrefillTopic, setPendingPrefillTopic] = useState<string | null>(null);
  const [dismissedPrefillTopic, setDismissedPrefillTopic] = useState<string | null>(null);
  const [reasonTouched, setReasonTouched] = useState(false);
  /** Manual rows validate after the operator touches/blurs them, not the instant they are added. */
  const [touchedRows, setTouchedRows] = useState<Set<number>>(() => new Set());
  const [focusValueUid, setFocusValueUid] = useState<number | null>(null);
  const [pendingRemoveFocus, setPendingRemoveFocus] = useState<number | null>(null);
  const addButtonRef = useRef<HTMLButtonElement>(null);
  /** Guards topic-change loads: a slower earlier response must not overwrite a newer topic. */
  const loadSequence = useRef(0);
  // One requestId per form state: a retry of the same submit replays server-side instead of
  // creating a second job; any edit rotates it (the payload changed, so it is a new attempt).
  const [requestId, setRequestId] = useState(() => newRequestId());
  const rotateRequestId = useCallback(() => setRequestId(newRequestId()), []);
  const trigger = useTriggerJob();

  useEffect(() => {
    const previousTitle = document.title;
    document.title = 'Trigger job · AEM Job Manager';
    return () => {
      document.title = previousTitle;
    };
  }, []);

  const applyTemplate = useCallback((template: TriggerTemplate, hint: string | null) => {
    setTopic(template.topic);
    setLoadedTemplateId(template.jobId);
    setTemplateOmitted(template.omitted);
    setRows(template.entries.map(templateRow));
    setRemovedKeys([]);
    setPendingPrefillTopic(null);
    setDismissedPrefillTopic(null);
    setPrefillHint(hint);
    rotateRequestId();
  }, [rotateRequestId]);

  const loadTemplate = useCallback(async (jobId: string) => {
    const id = jobId.trim();
    if (!id) return;
    const sequence = ++loadSequence.current;
    setTemplateBusy(true);
    try {
      const template = await fetchTriggerTemplate(id);
      if (loadSequence.current !== sequence) return;
      applyTemplate(template, null);
      notify('success', 'Template loaded', `${template.entries.length} parameters from ${template.jobId}.`);
    } catch (error) {
      if (loadSequence.current !== sequence) return;
      notify('error', 'Template not loaded', error instanceof Error ? error.message : 'The job could not be read.');
    } finally {
      if (loadSequence.current === sequence) setTemplateBusy(false);
    }
  }, [applyTemplate, notify]);

  const loadByTopic = useCallback(async (wantedTopic: string) => {
    const sequence = ++loadSequence.current;
    setPendingPrefillTopic(null);
    // A failed topic change must never leave the previous topic's template attached to the new
    // topic: clear the template state before awaiting the replacement.
    setRows([]);
    setLoadedTemplateId(null);
    setRemovedKeys([]);
    setTemplateOmitted(false);
    setTemplateBusy(true);
    try {
      const template = await fetchTriggerTemplateByTopic(wantedTopic);
      if (loadSequence.current !== sequence) return;
      applyTemplate(template, `Prefilled from last successful job ${shortId(template.jobId)}.`);
    } catch (error) {
      if (loadSequence.current !== sequence) return;
      setPrefillHint(templateLoadHint(error));
    } finally {
      if (loadSequence.current === sequence) setTemplateBusy(false);
    }
  }, [applyTemplate]);

  /**
   * Topic change (refinement): a clean form (empty, or only untouched template rows)
   * auto-loads the last successful job's parameters; a form with the user's own edits is
   * never clobbered — it gets an explicit Replace/Keep prompt instead.
   */
  const onTopicChange = (next: string) => {
    rotateRequestId();
    setTopic(next);
    setPrefillHint(null);
    if (!next) {
      setPendingPrefillTopic(null);
      return;
    }
    const clean = rows.length === 0
      || (loadedTemplateId !== null && removedKeys.length === 0
        && rows.every((row) => row.fromTemplate && !row.dirty));
    if (clean) {
      setRows([]);
      setLoadedTemplateId(null);
      setRemovedKeys([]);
      setTemplateOmitted(false);
      setPendingPrefillTopic(null);
      void loadByTopic(next);
    } else if (dismissedPrefillTopic !== next) {
      setPendingPrefillTopic(next);
    }
  };

  const handedOver = useRef(false);
  useEffect(() => {
    if (templateJobId && !handedOver.current) {
      handedOver.current = true;
      void loadTemplate(templateJobId);
    }
  }, [loadTemplate, templateJobId]);

  const markRowTouched = useCallback((uid: number) => {
    setTouchedRows((current) => (current.has(uid) ? current : new Set(current).add(uid)));
  }, []);

  const updateRow = (uid: number, patch: Partial<ParamRow>) => {
    markRowTouched(uid);
    rotateRequestId();
    setRows((current) => current.map((row) => (row.uid === uid ? { ...row, ...patch, dirty: true } : row)));
  };

  /**
   * Keep mine after a topic change: the old template belonged to the old topic, so it can no
   * longer be attached. Visible rows become plain parameters for the new topic; template-only
   * hidden (redacted) or truncated display values cannot be carried safely and are dropped.
   */
  const keepMine = () => {
    if (!pendingPrefillTopic) return;
    const droppedProtected = rows.some((row) => (row.redacted || row.truncated) && !row.dirty);
    rotateRequestId();
    setRows((current) => current
      .filter((row) => !((row.redacted || row.truncated) && !row.dirty))
      .map((row) => ({
        ...row, fromTemplate: false, originalKey: null, dirty: true,
        redacted: false, truncated: false,
      })));
    setLoadedTemplateId(null);
    setRemovedKeys([]);
    setTemplateOmitted(false);
    setPrefillHint(droppedProtected
      ? 'Kept your parameters; template-only hidden or truncated values were not kept.'
      : 'Kept your parameters.');
    setDismissedPrefillTopic(pendingPrefillTopic);
    setPendingPrefillTopic(null);
  };

  const removeRow = (row: ParamRow) => {
    const index = rows.findIndex((candidate) => candidate.uid === row.uid);
    rotateRequestId();
    setRows((current) => current.filter((candidate) => candidate.uid !== row.uid));
    setPendingRemoveFocus(index < 0 ? 0 : index);
    // A renamed template row must remove the key the template stored, not its new name.
    const removalKey = row.originalKey ?? (row.fromTemplate ? row.key : null);
    if (removalKey) {
      setRemovedKeys((current) => (current.includes(removalKey) ? current : [...current, removalKey]));
    }
  };

  const includedRows = rows.filter((row) => !row.fromTemplate || row.dirty);
  const nameError = (row: ParamRow): string | undefined => {
    const key = row.key.trim();
    if (!key) return 'Give the parameter a name.';
    if (PLATFORM_PREFIXES.some((prefix) => key.startsWith(prefix)) || key.startsWith('ajm:requeued')
      || key === 'ajm:rootJobId') {
      return 'Platform-owned names cannot be set.';
    }
    if (rows.some((other) => other.uid !== row.uid && other.key.trim() === key)) return 'Duplicate parameter name.';
    return undefined;
  };
  const valueError = (row: ParamRow): string | undefined => {
    if (row.type !== 'number') return undefined;
    if (row.value.trim() === '') return 'Enter a number.';
    return Number.isFinite(Number(row.value)) ? undefined : 'Not a number.';
  };
  const rowErrors = (row: ParamRow): { name?: string; value?: string } => {
    const active = !row.fromTemplate || row.dirty;
    // A freshly added blank row is not an error yet; show validation once the row is edited/blurred.
    const show = active && (row.fromTemplate ? true : touchedRows.has(row.uid));
    return {
      name: show ? nameError(row) : undefined,
      value: show ? valueError(row) : undefined,
    };
  };
  // an untouched blank manual row is not an error; excluding it keeps submit enabled and
    // prevents an empty parameter name from being sent.
  const isUntouchedBlank = (row: ParamRow) =>
    !row.fromTemplate && !touchedRows.has(row.uid) && !row.key.trim() && !row.value.trim();
  const submittableRows = includedRows.filter((row) => !isUntouchedBlank(row));
  const hasRowErrors = submittableRows.some((row) => nameError(row) !== undefined || valueError(row) !== undefined);
  const requireReason = meta.features.requireReason !== false;
  const reasonTooShort = requireReason && reason.trim().length < meta.limits.minReasonLength;
  const reasonInvalid = requireReason && reasonTouched && reasonTooShort;
  const canSubmit = permitted && topic !== '' && !hasRowErrors && !reasonTooShort
    && !trigger.isPending && !templateBusy && pendingPrefillTopic === null;

  useEffect(() => {
    if (focusValueUid === null) return;
    const field = document.getElementById(`ajm-param-value-${focusValueUid}`);
    setFocusValueUid(null);
    field?.focus();
  }, [focusValueUid, rows]);

  useEffect(() => {
    if (pendingRemoveFocus === null) return;
    setPendingRemoveFocus(null);
    const buttons = Array.from(document.querySelectorAll<HTMLButtonElement>('[data-param-remove]'));
    const target = buttons.length > 0
      ? buttons[Math.min(pendingRemoveFocus, buttons.length - 1)]
      : addButtonRef.current;
    target?.focus();
  }, [pendingRemoveFocus, rows]);

  const submit = () => {
    if (!canSubmit) return;
    setSubmitError(undefined);
    const params: Record<string, string | number | boolean> = {};
    const removals = new Set(removedKeys);
    submittableRows.forEach((row) => {
      const key = row.key.trim();
      // A template row the operator renamed keeps its server key unless it is removed too.
      if (row.originalKey && row.originalKey !== key) removals.add(row.originalKey);
      params[key] = submissionParamValue(row);
    });
    trigger.mutate(
      {
        topic,
        params,
        removeKeys: [...removals],
        templateJobId: loadedTemplateId ?? undefined,
        reason,
        requestId,
      },
      {
        onSuccess: (result) => {
          notify(
            'success',
            result.replayed ? 'Already triggered' : 'Job triggered',
            result.replayed
              ? `This submission already created job ${result.jobId}; nothing ran twice.`
              : result.message,
          );
          onOpenJob(result.jobId);
        },
        onError: (error: Error) => setSubmitError(error.message),
      },
    );
  };

  return (
    <main className="ajm-main" id="ajm-main" tabIndex={-1}>
      <div className="ajm-page-heading">
        <div>
          <h1 id="ajm-trigger-title">Trigger job</h1>
          <p>Create one job now on a catalog topic, with parameters you supply.</p>
        </div>
      </div>

      {refusal ? (
        <output className="ajm-banner ajm-banner--warning" id="ajm-trigger-refusal" data-trigger-refusal="">
          <div>{refusal}</div>
        </output>
      ) : null}

      <form
        className="ajm-trigger"
        aria-labelledby="ajm-trigger-title"
        onSubmit={(event) => {
          event.preventDefault();
          submit();
        }}
      >
        <fieldset disabled={!permitted} className="ajm-trigger__body">
          <legend className="ajm-sr-only">Trigger job parameters</legend>
          <section className="ajm-card" aria-label="Topic and template" aria-busy={templateBusy}>
            <h2>Topic and template</h2>
            <label className="ajm-field">
              <span className="ajm-field__label">Topic</span>
              <select
                value={topic}
                aria-required
                onChange={(event) => onTopicChange(event.target.value)}
              >
                <option value="">Choose a topic…</option>
                {topics.map((entry) => (
                  <option key={entry.topic} value={entry.topic}>{entry.label} — {entry.topic}</option>
                ))}
              </select>
            </label>
            {/* Outside the label: hints and the prompt are not part of the Topic control's name. */}
            {topics.length === 0 ? (
              <small className="ajm-muted">No topics are in scope for this role on this instance.</small>
            ) : null}
            {prefillHint ? (
              <output className="ajm-muted">{prefillHint}</output>
            ) : null}
            {pendingPrefillTopic ? (
              <div className="ajm-trigger__prefill-prompt">
                <span role="status">Load parameters from the last successful job on this topic?</span>
                <span className="ajm-trigger__prefill-actions">
                  <button
                    type="button"
                    className="ajm-link"
                    disabled={templateBusy}
                    onClick={() => void loadByTopic(pendingPrefillTopic)}
                  >
                    Replace mine
                  </button>
                  <span aria-hidden="true">·</span>
                  <button
                    type="button"
                    className="ajm-link"
                    disabled={templateBusy}
                    onClick={keepMine}
                  >
                    Keep mine
                  </button>
                </span>
              </div>
            ) : null}

            <div className="ajm-trigger__template">
              <h3>Start from an existing job</h3>
              <p className="ajm-muted">
                Loading a job prefills its parameters as a template. Values hidden by redaction stay
                server-side unless you replace or remove them.
              </p>
              <div className="ajm-trigger__template-load">
                <label className="ajm-field ajm-field--inline">
                  <span className="ajm-field__label">Job id</span>
                  <input
                    type="text"
                    value={templateInput}
                    placeholder="Paste a job id"
                    autoComplete="off"
                    spellCheck={false}
                    onChange={(event) => setTemplateInput(event.target.value)}
                  />
                </label>
                <button
                  type="button"
                  className="ajm-button ajm-button--secondary"
                  disabled={templateBusy || !templateInput.trim()}
                  onClick={() => void loadTemplate(templateInput)}
                >
                  {templateBusy ? 'Loading…' : 'Load parameters'}
                </button>
                {loadedTemplateId ? (
                  <span className="ajm-muted ajm-trigger__loaded">Template: {loadedTemplateId}</span>
                ) : null}
              </div>
              {templateOmitted ? (
                <output className="ajm-muted ajm-trigger__template-omitted">
                  Some template parameters were omitted from the display by the size cap and will be
                  carried over unchanged; they cannot be edited or removed here.
                </output>
              ) : null}
            </div>
          </section>

          <section className="ajm-card" aria-label="Parameters" aria-busy={templateBusy}>
            <h2>Parameters</h2>
            {rows.length === 0 ? (
              <p className="ajm-muted">No parameters yet. Add a name and value, or load a template above.</p>
            ) : (
              <div className="ajm-trigger__rows">
                {rows.map((row) => {
                  const errors = rowErrors(row);
                  const error = [errors.name, errors.value].filter(Boolean).join(' ') || undefined;
                  const errorId = `ajm-param-error-${row.uid}`;
                  // Redacted and truncated template values are display-only: editing their name,
                  // type or text before "Replace" would submit the hidden/cut string as the value.
                  const protectedRow = (row.redacted || row.truncated) && !row.dirty;
                  let valueControl: ReactNode = null;
                  if (protectedRow) {
                    valueControl = (
                      <div className="ajm-field ajm-trigger__value">
                        <span className="ajm-field__label">Value</span>
                        <div className="ajm-trigger__protected">
                          <span className="ajm-trigger__protected-value ajm-muted" title={row.key}>
                            {row.redacted
                              ? '[REDACTED — kept from the template]'
                              : '[TRUNCATED — kept from the template]'}
                          </span>
                          <button
                            type="button"
                            className="ajm-link"
                            aria-label={`Replace parameter ${row.key}`}
                            disabled={templateBusy}
                            onClick={() => {
                              setFocusValueUid(row.uid);
                              updateRow(row.uid, { redacted: false, truncated: false, value: '' });
                            }}
                          >
                            Replace
                          </button>
                        </div>
                      </div>
                    );
                  } else if (row.type === 'boolean') {
                    valueControl = (
                      <label className="ajm-field ajm-trigger__value">
                        <span className="ajm-field__label">Value</span>
                        <select
                          id={`ajm-param-value-${row.uid}`}
                          value={row.value === 'true' ? 'true' : 'false'}
                          disabled={templateBusy}
                          aria-label={`Parameter value ${row.key || row.uid}`}
                          aria-invalid={errors.value ? true : undefined}
                          aria-describedby={errors.value ? errorId : undefined}
                          onBlur={() => markRowTouched(row.uid)}
                          onChange={(event) => updateRow(row.uid, { value: event.target.value })}
                        >
                          <option value="true">true</option>
                          <option value="false">false</option>
                        </select>
                      </label>
                    );
                  } else {
                    valueControl = (
                      <label className="ajm-field ajm-trigger__value">
                        <span className="ajm-field__label">Value</span>
                        <input
                          id={`ajm-param-value-${row.uid}`}
                          type="text"
                          inputMode={row.type === 'number' ? 'decimal' : undefined}
                          value={row.value}
                          disabled={templateBusy}
                          aria-label={`Parameter value ${row.key || row.uid}`}
                          aria-invalid={errors.value ? true : undefined}
                          aria-describedby={errors.value ? errorId : undefined}
                          onBlur={() => markRowTouched(row.uid)}
                          onChange={(event) => updateRow(row.uid, { value: event.target.value })}
                        />
                      </label>
                    );
                  }
                  return (
                    <div key={row.uid} className="ajm-trigger__row" data-template={row.fromTemplate || undefined}>
                      <label className="ajm-field ajm-trigger__name">
                        <span className="ajm-field__label">Name</span>
                        <input
                          type="text"
                          value={row.key}
                          disabled={protectedRow || templateBusy}
                          autoComplete="off"
                          spellCheck={false}
                          aria-label={`Parameter name ${row.uid}`}
                          aria-invalid={errors.name ? true : undefined}
                          aria-describedby={errors.name ? errorId : undefined}
                          onBlur={() => markRowTouched(row.uid)}
                          onChange={(event) => updateRow(row.uid, { key: event.target.value })}
                        />
                      </label>
                      <label className="ajm-field ajm-trigger__type">
                        <span className="ajm-field__label">Type</span>
                        <select
                          value={row.type}
                          disabled={protectedRow || templateBusy}
                          aria-label={`Parameter type ${row.key || row.uid}`}
                          onBlur={() => markRowTouched(row.uid)}
                          onChange={(event) => updateRow(row.uid, { type: event.target.value as ParamType })}
                        >
                          <option value="string">Text</option>
                          <option value="number">Number</option>
                          <option value="boolean">True/false</option>
                        </select>
                      </label>
                      {valueControl}
                      <button
                        type="button"
                        className="ajm-icon-button ajm-trigger__remove"
                        data-param-remove=""
                        disabled={templateBusy}
                        aria-label={`Remove parameter ${row.key || 'unnamed'}`}
                        title="Remove parameter"
                        onClick={() => removeRow(row)}
                      >
                        {row.fromTemplate ? <X size={14} aria-hidden /> : <Trash2 size={14} aria-hidden />}
                      </button>
                      {error ? (
                        <span id={errorId} className="ajm-form__error ajm-trigger__row-error" role="alert">{error}</span>
                      ) : null}
                    </div>
                  );
                })}
              </div>
            )}
            <button
              ref={addButtonRef}
              type="button"
              className="ajm-button ajm-button--secondary"
              disabled={templateBusy}
              onClick={() => {
                rotateRequestId();
                setRows((current) => [...current, blankRow()]);
              }}
            >
              <Plus size={14} aria-hidden /> Add parameter
            </button>
          </section>

          <section className="ajm-card" aria-label="Reason and submit">
            <h2>Reason</h2>
            {requireReason ? (
              <div className="ajm-field">
                <label
                  className="ajm-field__label ajm-trigger__reason-label"
                  htmlFor="ajm-trigger-reason"
                >
                  Why is this job being triggered?
                </label>
                <textarea
                  id="ajm-trigger-reason"
                  value={reason}
                  rows={2}
                  aria-invalid={reasonInvalid}
                  aria-required
                  aria-describedby="ajm-trigger-reason-hint"
                  onChange={(event) => {
                    setReasonTouched(true);
                    rotateRequestId();
                    setReason(event.target.value);
                  }}
                  onBlur={() => setReasonTouched(true)}
                />
                <small id="ajm-trigger-reason-hint" className="ajm-muted">
                  At least {meta.limits.minReasonLength} characters. Recorded in the audit trail.
                </small>
              </div>
            ) : (
              <div className="ajm-field">
                <label
                  className="ajm-field__label ajm-trigger__reason-label"
                  htmlFor="ajm-trigger-reason"
                >
                  Reason (optional on this instance)
                </label>
                <textarea
                  id="ajm-trigger-reason"
                  value={reason}
                  rows={2}
                  onChange={(event) => {
                    rotateRequestId();
                    setReason(event.target.value);
                  }}
                />
              </div>
            )}
            <p className="ajm-muted">
              Parameters are stored on the job itself — don&apos;t paste secrets here.
            </p>
            {submitError ? (
              <div className="ajm-inline-error" role="alert">{submitError}</div>
            ) : null}
            <button type="submit" className="ajm-button ajm-button--primary" disabled={!canSubmit}>
              <Play size={14} aria-hidden /> {trigger.isPending ? 'Triggering…' : 'Trigger job now'}
            </button>
          </section>
        </fieldset>
      </form>
    </main>
  );
}
