import { cleanup, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { Meta } from '../api/types';
import { TriggerJobPage } from '../components/TriggerJobPage';

vi.mock('../api/client', async () => (await import('./apiClientMock')).apiClientMock());

import {
  ApiError, fetchTriggerTemplate, fetchTriggerTemplateByTopic, triggerJob,
  type TriggerTemplate,
} from '../api/client';

const adminCaps = {
  role: 'admin' as const, canView: true, canStop: true, canRetry: true, canRemove: true,
  canRequeue: true, canViewAudit: true, readOnlyMode: false, writable: true,
};

function meta(over: Partial<Meta> = {}): Meta {
  return {
    title: 'Jobs', version: '1.0.0', instanceId: 'instance-1', generatedAt: '2026-12-11T09:00:00Z',
    csrfTokenUrl: '/libs/granite/csrf/token.json', user: { id: 'admin', role: 'admin' },
    capabilities: adminCaps,
    topics: [
      { topic: 'com/acme/export', label: 'Export' },
      { topic: 'com/acme/import', label: 'Import' },
      { topic: 'com/other/thing', label: 'Other' },
    ],
    defaults: { scope: 'custom', limit: 100 },
    limits: { maxLimit: 500, maxExportRows: 5000, minReasonLength: 3, auditRetentionDays: 90 },
    features: {},
    readOnlyMode: false,
    runModes: 'author',
    ...over,
  };
}

function template(over: Partial<TriggerTemplate> = {}): TriggerTemplate {
  return {
    jobId: 'job-tpl-1234567890abcdef',
    topic: 'com/acme/import',
    omitted: false,
    entries: [
      { key: 'demo', value: 'real', valueType: 'string', redacted: false, truncated: false },
      { key: 'delayMs', value: '5000', valueType: 'number', redacted: false, truncated: false },
      { key: 'enabled', value: 'true', valueType: 'boolean', redacted: false, truncated: false },
      { key: 'apiToken', value: '[REDACTED]', valueType: 'string', redacted: true, truncated: false },
    ],
    ...over,
  };
}

let client: QueryClient;
let notify: ReturnType<typeof vi.fn>;
let onOpenJob: ReturnType<typeof vi.fn>;

beforeEach(() => {
  client = new QueryClient({
    defaultOptions: { queries: { retry: false, gcTime: Infinity }, mutations: { retry: false } },
  });
  notify = vi.fn();
  onOpenJob = vi.fn();
  // reset, not clear: a test that queues once-values must not leak them into the next test.
  vi.resetAllMocks();
});

afterEach(() => {
  cleanup();
  client.clear();
  document.title = '';
});

function renderPage(metaOver: Partial<Meta> = {}, props: Partial<Parameters<typeof TriggerJobPage>[0]> = {}) {
  return render(
    <QueryClientProvider client={client}>
      <TriggerJobPage
        meta={meta(metaOver)}
        notify={notify as never}
        onOpenJob={onOpenJob as never}
        {...props}
      />
    </QueryClientProvider>,
  );
}

const topicSelect = () => screen.getByLabelText('Topic') as HTMLSelectElement;
const submitButton = () => screen.getByRole('button', { name: /Trigger job now|Triggering…/ });
const valueInputs = () => screen.getAllByLabelText(/Parameter value/) as HTMLInputElement[];
const nameInputs = () => screen.getAllByLabelText(/Parameter name/) as HTMLInputElement[];

describe('the Trigger job page', () => {
  it('renders the heading, sets the document title, filters scoped topics and sorts by label', () => {
    const { unmount } = renderPage({
      capabilities: { ...adminCaps, topicPrefixes: ['com/acme/'] },
    });
    expect(screen.getByRole('heading', { name: 'Trigger job', level: 1 })).toBeInTheDocument();
    expect(document.title).toBe('Trigger job · AEM Job Manager');
    const options = Array.from(topicSelect().options).map((option) => option.value);
    // Scoped to com/acme/*, sorted by label: Export before Import; com/other is excluded.
    expect(options).toEqual(['', 'com/acme/export', 'com/acme/import']);
    expect(screen.queryByText(/com\/other\/thing/)).toBeNull();
    unmount();
    expect(document.title).toBe('');
  });

  it('says why a viewer or frozen console cannot trigger and disables the whole form', () => {
    const viewer = { ...adminCaps, role: 'viewer' as const };
    const { unmount } = renderPage({ capabilities: viewer });
    expect(screen.getAllByText('Triggering a job requires the operator role.')).toHaveLength(1);
    expect(screen.getByRole('button', { name: 'Trigger job now' })).toBeDisabled();
    expect(document.querySelector('fieldset.ajm-trigger__body')).toBeDisabled();
    unmount();

    renderPage({ capabilities: { ...adminCaps, writable: false, readOnlyMode: true } });
    expect(screen.getAllByText(/console is in read-only mode, so a job cannot be triggered/)).toHaveLength(1);
    expect(document.querySelector('fieldset.ajm-trigger__body')).toBeDisabled();
  });

  it('says when no catalog topics are in scope', () => {
    renderPage({ topics: [] });
    expect(screen.getByText('No topics are in scope for this role on this instance.')).toBeInTheDocument();
  });

  // --- manual template ------------------------------------------------------------------------

  it('loads a template by job id, renders typed rows and flags omitted display entries', async () => {
    vi.mocked(fetchTriggerTemplate).mockResolvedValue(template({ omitted: true }));
    renderPage();

    const load = screen.getByRole('button', { name: 'Load parameters' });
    expect(load).toBeDisabled();
    fireEvent.change(screen.getByPlaceholderText('Paste a job id'), { target: { value: ' job-tpl ' } });
    fireEvent.click(load);

    await waitFor(() => expect(fetchTriggerTemplate).toHaveBeenCalledWith('job-tpl'));
    expect(await screen.findByText(/Template: job-tpl-1234567890abcdef/)).toBeInTheDocument();
    expect(notify).toHaveBeenCalledWith('success', 'Template loaded', '4 parameters from job-tpl-1234567890abcdef.');
    expect(screen.getByText(/Some template parameters were omitted/)).toBeInTheDocument();
    expect(screen.getByText(/Some template parameters were omitted/)).not.toHaveTextContent(
      /removed by name/,
    );
    expect(topicSelect().value).toBe('com/acme/import');
    // Rows: text, number, boolean and redacted template value.
    expect(screen.getByLabelText('Parameter value demo')).toHaveValue('real');
    expect(screen.getByLabelText('Parameter value delayMs')).toHaveValue('5000');
    expect((screen.getByLabelText('Parameter value enabled') as HTMLSelectElement).value).toBe('true');
    expect(screen.getByText('[REDACTED — kept from the template]')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Replace parameter apiToken' })).toBeInTheDocument();
  });

  it('reports a template load failure without clearing the form', async () => {
    vi.mocked(fetchTriggerTemplate).mockRejectedValue(new Error('The job could not be read.'));
    renderPage();
    fireEvent.change(screen.getByPlaceholderText('Paste a job id'), { target: { value: 'job-x' } });
    fireEvent.click(screen.getByRole('button', { name: 'Load parameters' }));
    await waitFor(() => expect(notify).toHaveBeenCalledWith('error', 'Template not loaded', 'The job could not be read.'));
    // No rows were created from a failed load.
    expect(screen.getByText(/No parameters yet/)).toBeInTheDocument();
  });

  it('loads a template handed over from a job detail page on mount', async () => {
    vi.mocked(fetchTriggerTemplate).mockResolvedValue(template());
    renderPage({}, { templateJobId: 'job-handoff' });
    await waitFor(() => expect(fetchTriggerTemplate).toHaveBeenCalledWith('job-handoff'));
    expect(await screen.findByLabelText('Parameter value demo')).toHaveValue('real');
  });

  // --- topic auto-prefill ---------------------------------------------------------------------

  it('auto-prefills a clean form from the last successful job on the chosen topic', async () => {
    vi.mocked(fetchTriggerTemplateByTopic).mockResolvedValue(template());
    renderPage();

    fireEvent.change(topicSelect(), { target: { value: 'com/acme/import' } });
    await waitFor(() => expect(fetchTriggerTemplateByTopic).toHaveBeenCalledWith('com/acme/import'));

    expect(await screen.findByText(/Prefilled from last successful job/)).toBeInTheDocument();
    expect(screen.getByLabelText('Parameter value demo')).toHaveValue('real');
    expect(screen.getByText(/Template: job-tpl-1234567890abcdef/)).toBeInTheDocument();
  });

  it('explains when a topic has no successful job or the lookup fails', async () => {
    vi.mocked(fetchTriggerTemplateByTopic)
      .mockRejectedValueOnce(new ApiError(404, 'NO_SUCCESSFUL_JOB', 'none'))
      .mockRejectedValueOnce(new Error('network down'));
    renderPage();

    fireEvent.change(topicSelect(), { target: { value: 'com/acme/import' } });
    expect(await screen.findByText('No successful job on this topic yet — enter parameters manually.'))
      .toBeInTheDocument();

    // The select is still on the first topic; switching to another triggers the failure path.
    fireEvent.change(topicSelect(), { target: { value: 'com/acme/export' } });
    expect(await screen.findByText('network down')).toBeInTheDocument();
  });

  it('ignores a stale prefills response that arrives after a newer topic', async () => {
    let resolveFirst: (value: TriggerTemplate) => void = () => undefined;
    let resolveSecond: (value: TriggerTemplate) => void = () => undefined;
    const first = new Promise<TriggerTemplate>((resolve) => { resolveFirst = resolve; });
    const second = new Promise<TriggerTemplate>((resolve) => { resolveSecond = resolve; });
    vi.mocked(fetchTriggerTemplateByTopic)
      .mockReturnValueOnce(first)
      .mockReturnValueOnce(second);
    renderPage();

    fireEvent.change(topicSelect(), { target: { value: 'com/acme/import' } });
    fireEvent.change(topicSelect(), { target: { value: 'com/acme/export' } });
    resolveSecond(template({ jobId: 'newer-job', topic: 'com/acme/export', entries: [
      { key: 'so', value: 'latest', valueType: 'string', redacted: false, truncated: false },
    ] }));
    expect(await screen.findByLabelText('Parameter value so')).toHaveValue('latest');

    // The earlier response resolves late and must not overwrite the newer topic's params.
    resolveFirst(template({ jobId: 'older-job', topic: 'com/acme/import', entries: [
      { key: 'stale', value: 'old', valueType: 'string', redacted: false, truncated: false },
    ] }));
    await waitFor(() => expect(fetchTriggerTemplateByTopic).toHaveBeenCalledTimes(2));
    expect(screen.queryByLabelText('Parameter value stale')).toBeNull();
    expect(screen.getByLabelText('Parameter value so')).toHaveValue('latest');
  });

  it('never overwrites typed edits: prompts Replace/Keep, then honours each choice', async () => {
    vi.mocked(fetchTriggerTemplateByTopic)
      .mockResolvedValueOnce(template())
      .mockResolvedValueOnce(template({ jobId: 'replacement-job', entries: [
        { key: 'replaced', value: 'yes', valueType: 'string', redacted: false, truncated: false },
      ] }))
      .mockResolvedValueOnce(template({ jobId: 'third-job', topic: 'com/acme/export', entries: [] }));
    renderPage();

    fireEvent.change(topicSelect(), { target: { value: 'com/acme/import' } });
    const demoValue = await screen.findByLabelText('Parameter value demo');
    // Edit a template row -> the form is dirty.
    fireEvent.change(demoValue, { target: { value: 'mine' } });
    expect(demoValue).toHaveValue('mine');

    fireEvent.change(topicSelect(), { target: { value: 'com/acme/export' } });
    const prompt = await screen.findByText(/Load parameters from the last successful job on this topic\?/);
    expect(prompt.closest('.ajm-trigger__prefill-prompt')).not.toBeNull();
    expect(fetchTriggerTemplateByTopic).toHaveBeenCalledTimes(1);
    expect(screen.getByLabelText('Parameter value demo')).toHaveValue('mine');

    // Keep mine dismisses the prompt and keeps the typed value.
    fireEvent.click(screen.getByRole('button', { name: 'Keep mine' }));
    expect(screen.queryByText(/Load parameters from the last successful job on this topic\?/)).toBeNull();
    expect(screen.getByLabelText('Parameter value demo')).toHaveValue('mine');

    // Another topic asks again; Replace mine loads the replacement template.
    fireEvent.change(topicSelect(), { target: { value: 'com/acme/import' } });
    fireEvent.click(await screen.findByRole('button', { name: 'Replace mine' }));
    await waitFor(() => expect(fetchTriggerTemplateByTopic).toHaveBeenCalledTimes(2));
    expect(await screen.findByLabelText('Parameter value replaced')).toHaveValue('yes');
    expect(screen.getByText(/Prefilled from last successful job/)).toBeInTheDocument();

    // Clean template form again -> choosing another topic auto-loads without a prompt. A template
    // with no displayed params applies as an empty row set.
    fireEvent.change(topicSelect(), { target: { value: 'com/acme/export' } });
    await waitFor(() => expect(fetchTriggerTemplateByTopic).toHaveBeenCalledTimes(3));
    expect(await screen.findByText(/No parameters yet/)).toBeInTheDocument();
  });

  // --- parameter rows + validation ------------------------------------------------------------

  it('adds and edits rows of each type and blocks invalid names/values', async () => {
    renderPage();
    // Selecting a real topic invokes the auto-prefill lookup; with none found the form stays empty.
    vi.mocked(fetchTriggerTemplateByTopic).mockRejectedValueOnce(new ApiError(404, 'NO_SUCCESSFUL_JOB', 'none'));
    fireEvent.change(topicSelect(), { target: { value: 'com/acme/import' } });
    await screen.findByText('No successful job on this topic yet — enter parameters manually.');

    // A freshly added blank row does not shout an alert before interaction; blurring Name
    // surfaces the required error on that input (not Value).
    fireEvent.click(screen.getByRole('button', { name: /Add parameter/ }));
    expect(screen.queryByText('Give the parameter a name.')).toBeNull();
    expect(submitButton()).toBeDisabled();
    fireEvent.blur(nameInputs()[0]);
    expect(screen.getByText('Give the parameter a name.')).toBeInTheDocument();
    const blankName = nameInputs()[0] as HTMLInputElement;
    expect(blankName).toHaveAttribute('aria-invalid', 'true');
    const nameErrorId = blankName.getAttribute('aria-describedby');
    expect(nameErrorId).toBeTruthy();
    expect(document.getElementById(nameErrorId as string)).toHaveTextContent('Give the parameter a name.');
    expect(valueInputs()[0].getAttribute('aria-invalid')).toBeNull();

    // a.) a platform-owned key is refused
    fireEvent.change(nameInputs()[0], { target: { value: 'jcr:uuid' } });
    expect(screen.getByText('Platform-owned names cannot be set.')).toBeInTheDocument();

    // d.) number type must accept a number, and an empty numeric value is not silently 0
    fireEvent.change(nameInputs()[0], { target: { value: 'retries' } });
    fireEvent.change(screen.getByLabelText(/Parameter type retries/), { target: { value: 'number' } });
    expect(screen.getByText('Enter a number.')).toBeInTheDocument();
    expect(submitButton()).toBeDisabled();
    fireEvent.change(screen.getByLabelText('Parameter value retries'), { target: { value: 'many' } });
    expect(screen.getByText('Not a number.')).toBeInTheDocument();
    expect(submitButton()).toBeDisabled();
    fireEvent.change(screen.getByLabelText('Parameter value retries'), { target: { value: '42' } });
    expect(screen.queryByText('Not a number.')).toBeNull();

    // b.) duplicate name is refused
    fireEvent.click(screen.getByRole('button', { name: /Add parameter/ }));
    fireEvent.change(nameInputs()[1], { target: { value: 'retries' } });
    expect(screen.getAllByText('Duplicate parameter name.').length).toBeGreaterThan(0);
    expect(submitButton()).toBeDisabled();

    // c.) a boolean row is a true/false select
    fireEvent.change(nameInputs()[1], { target: { value: 'dryRun' } });
    fireEvent.change(screen.getByLabelText(/Parameter type dryRun/), { target: { value: 'boolean' } });
    const boolSelect = screen.getByLabelText('Parameter value dryRun') as HTMLSelectElement;
    expect(boolSelect.value).toBe('false');
    fireEvent.change(boolSelect, { target: { value: 'true' } });
    expect(boolSelect.value).toBe('true');

    // A third text row accepts any text.
    fireEvent.click(screen.getByRole('button', { name: /Add parameter/ }));
    fireEvent.change(nameInputs()[2], { target: { value: 'path' } });
    fireEvent.change(valueInputs()[2], { target: { value: '/content/site' } });
    expect(submitButton()).toBeDisabled(); // reason still required

    fireEvent.change(screen.getByLabelText(/Why is this job being triggered/), { target: { value: 'incident 42' } });
    expect(submitButton()).toBeEnabled();
  });

 it('keeps submit enabled when an untouched blank parameter row is ignored', async () => {
    renderPage();
    vi.mocked(fetchTriggerTemplateByTopic).mockRejectedValueOnce(new ApiError(404, 'NO_SUCCESSFUL_JOB', 'none'));
    fireEvent.change(topicSelect(), { target: { value: 'com/acme/import' } });
    await screen.findByText('No successful job on this topic yet — enter parameters manually.');
    fireEvent.click(screen.getByRole('button', { name: /Add parameter/ }));
    fireEvent.change(screen.getByLabelText(/Why is this job being triggered/), { target: { value: 'incident 42' } });
    expect(submitButton()).toBeEnabled();
  });

  it('replaces a redacted template value explicitly and removes template rows by name', async () => {
    vi.mocked(fetchTriggerTemplateByTopic).mockResolvedValue(template());
    vi.mocked(triggerJob).mockResolvedValue({ jobId: 'new-job', topic: 'com/acme/import', replayed: false, message: 'Triggered.' });
    renderPage();

    fireEvent.change(topicSelect(), { target: { value: 'com/acme/import' } });
    await screen.findByLabelText('Parameter value demo');

    // Replace the redacted value with an explicit operator value, and focus the revealed input.
    fireEvent.click(screen.getByRole('button', { name: 'Replace parameter apiToken' }));
    const apiToken = screen.getByLabelText('Parameter value apiToken');
    expect(apiToken).toHaveFocus();
    fireEvent.change(apiToken, { target: { value: 'operator-new-token' } });

    // Remove the boolean template row: the removal travels as a removeKey.
    fireEvent.click(screen.getByRole('button', { name: 'Remove parameter enabled' }));

    fireEvent.change(screen.getByLabelText(/Why is this job being triggered/), { target: { value: 're-run' } });
    fireEvent.click(submitButton());

    await waitFor(() => expect(triggerJob).toHaveBeenCalled());
    const sent = vi.mocked(triggerJob).mock.calls[0][0];
    expect(sent.topic).toBe('com/acme/import');
    expect(sent.templateJobId).toBe('job-tpl-1234567890abcdef');
    expect(sent.removeKeys).toEqual(['enabled']);
    // Untouched template rows stay server-side (the server merges them from the raw payload);
    // only the operator's explicit replacement travels — never the display sentinel.
    expect(sent.params).toEqual({ apiToken: 'operator-new-token' });
    expect(sent.params).not.toHaveProperty('enabled');
    expect(sent.params).not.toHaveProperty('demo');
    expect(sent.reason).toBe('re-run');
    expect(typeof sent.requestId).toBe('string');
  });

  it('removing a manually added row does not add a removeKey', async () => {
    vi.mocked(triggerJob).mockResolvedValue({ jobId: 'new-job', topic: 'com/acme/import', replayed: false, message: 'Triggered.' });
    renderPage();
    vi.mocked(fetchTriggerTemplateByTopic).mockRejectedValueOnce(new ApiError(404, 'NO_SUCCESSFUL_JOB', 'none'));
    fireEvent.change(topicSelect(), { target: { value: 'com/acme/import' } });
    await screen.findByText(/No successful job/);

    fireEvent.click(screen.getByRole('button', { name: /Add parameter/ }));
    fireEvent.change(nameInputs()[0], { target: { value: 'path' } });
    fireEvent.change(valueInputs()[0], { target: { value: '/content/x' } });
    fireEvent.click(screen.getByRole('button', { name: 'Remove parameter path' }));
    expect(screen.getByText(/No parameters yet/)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /Add parameter/ })).toHaveFocus();

    fireEvent.click(screen.getByRole('button', { name: /Add parameter/ }));
    fireEvent.change(nameInputs()[0], { target: { value: 'path' } });
    fireEvent.change(valueInputs()[0], { target: { value: '/content/y' } });
    fireEvent.change(screen.getByLabelText(/Why is this job being triggered/), { target: { value: 'manual' } });
    fireEvent.click(submitButton());

    await waitFor(() => expect(triggerJob).toHaveBeenCalled());
    expect(vi.mocked(triggerJob).mock.calls[0][0].removeKeys).toEqual([]);
    expect(vi.mocked(triggerJob).mock.calls[0][0].params).toEqual({ path: '/content/y' });
    expect(vi.mocked(triggerJob).mock.calls[0][0].templateJobId).toBeUndefined();
  });

  // --- submit ---------------------------------------------------------------------------------

  it('submits typed params with a reason, opens the new job and toasts the result', async () => {
    vi.mocked(fetchTriggerTemplateByTopic).mockResolvedValue(template());
    vi.mocked(triggerJob).mockResolvedValue({
      jobId: 'created-1', topic: 'com/acme/import', replayed: false,
      message: 'Triggered job created-1 on topic com/acme/import.',
    });
    renderPage();
    fireEvent.change(topicSelect(), { target: { value: 'com/acme/import' } });
    fireEvent.change(await screen.findByLabelText('Parameter value demo'), { target: { value: 'changed' } });
    fireEvent.change(screen.getByLabelText(/Why is this job being triggered/), { target: { value: 'after deploy' } });
    fireEvent.click(submitButton());

    await waitFor(() => expect(triggerJob).toHaveBeenCalled());
    // Only the edited template row is submitted; untouched rows and the redacted sentinel stay
    // out of the browser payload (merged server-side).
    expect(vi.mocked(triggerJob).mock.calls[0][0].params).toEqual({ demo: 'changed' });
    expect(vi.mocked(triggerJob).mock.calls[0][0].templateJobId).toBe('job-tpl-1234567890abcdef');
    await waitFor(() => expect(onOpenJob).toHaveBeenCalledWith('created-1'));
    expect(notify).toHaveBeenCalledWith(
      'success', 'Job triggered', 'Triggered job created-1 on topic com/acme/import.',
    );
  });

  it('surfaces a refused trigger inline and re-enables the submit for a fix', async () => {
    vi.mocked(fetchTriggerTemplateByTopic).mockRejectedValueOnce(new ApiError(404, 'NO_SUCCESSFUL_JOB', 'none'));
    vi.mocked(triggerJob).mockRejectedValue(new Error('Topic is not in the catalog.'));
    renderPage();
    fireEvent.change(topicSelect(), { target: { value: 'com/acme/import' } });
    await screen.findByText(/No successful job/);
    fireEvent.click(screen.getByRole('button', { name: /Add parameter/ }));
    fireEvent.change(nameInputs()[0], { target: { value: 'path' } });
    fireEvent.change(valueInputs()[0], { target: { value: '/content/x' } });
    fireEvent.change(screen.getByLabelText(/Why is this job being triggered/), { target: { value: 'manual' } });
    fireEvent.click(submitButton());

    expect(await screen.findByRole('alert')).toHaveTextContent('Topic is not in the catalog.');
    expect(onOpenJob).not.toHaveBeenCalled();
    expect(submitButton()).toBeEnabled();
  });

  it('tells the operator when a submission replayed instead of firing twice', async () => {
    vi.mocked(fetchTriggerTemplateByTopic).mockRejectedValueOnce(new ApiError(404, 'NO_SUCCESSFUL_JOB', 'none'));
    vi.mocked(triggerJob).mockResolvedValue({
      jobId: 'created-1', topic: 'com/acme/import', replayed: true, message: 'ignored',
    });
    renderPage();
    fireEvent.change(topicSelect(), { target: { value: 'com/acme/import' } });
    await screen.findByText(/No successful job/);
    fireEvent.change(screen.getByLabelText(/Why is this job being triggered/), { target: { value: 'retry' } });
    fireEvent.click(submitButton());

    await waitFor(() => expect(onOpenJob).toHaveBeenCalledWith('created-1'));
    expect(notify).toHaveBeenCalledWith(
      'success', 'Already triggered',
      'This submission already created job created-1; nothing ran twice.',
    );
  });

  it('does not require a reason when the instance disables it', async () => {
    vi.mocked(fetchTriggerTemplateByTopic).mockRejectedValueOnce(new ApiError(404, 'NO_SUCCESSFUL_JOB', 'none'));
    vi.mocked(triggerJob).mockResolvedValue({
      jobId: 'created-2', topic: 'com/acme/import', replayed: false, message: 'ok',
    });
    renderPage({ features: { requireReason: false } });
    expect(screen.getByText('Reason (optional on this instance)')).toBeInTheDocument();
    fireEvent.change(topicSelect(), { target: { value: 'com/acme/import' } });
    await screen.findByText(/No successful job/);
    expect(submitButton()).toBeEnabled();
    fireEvent.change(screen.getByLabelText('Reason (optional on this instance)'), { target: { value: 'optional note' } });
    fireEvent.click(submitButton());
    await waitFor(() => expect(triggerJob).toHaveBeenCalled());
    expect(vi.mocked(triggerJob).mock.calls[0][0].reason).toBe('optional note');
  });

  it('treats a non-scalar template value type as text', async () => {
    vi.mocked(fetchTriggerTemplateByTopic).mockResolvedValue(template({
      entries: [{ key: 'odd', value: 'x', valueType: 'other', redacted: false, truncated: false }],
    }));
    renderPage();
    fireEvent.change(topicSelect(), { target: { value: 'com/acme/import' } });
    expect(await screen.findByLabelText('Parameter value odd')).toHaveValue('x');
    expect((screen.getByLabelText(/Parameter type odd/) as HTMLSelectElement).value).toBe('string');
  });

  it('blocks submitting while the last-successful prefill request is still in flight', async () => {
    let resolveTemplate: (value: TriggerTemplate) => void = () => undefined;
    vi.mocked(fetchTriggerTemplateByTopic).mockReturnValue(
      new Promise<TriggerTemplate>((resolve) => { resolveTemplate = resolve; }),
    );
    renderPage();
    fireEvent.change(topicSelect(), { target: { value: 'com/acme/import' } });
    fireEvent.change(screen.getByLabelText(/Why is this job being triggered/), { target: { value: 'incident' } });
    expect(submitButton()).toBeDisabled();
    expect(screen.getByRole('button', { name: 'Loading…' })).toBeDisabled();
    expect(screen.getByRole('button', { name: /Add parameter/ })).toBeDisabled();

    resolveTemplate(template());
    expect(await screen.findByLabelText('Parameter value demo')).toHaveValue('real');
    expect(screen.getByRole('button', { name: /Add parameter/ })).toBeEnabled();
    expect(submitButton()).toBeEnabled();
  });

  it('detaches the old template on Keep mine and submits the kept visible params for the new topic', async () => {
    vi.mocked(fetchTriggerTemplateByTopic).mockResolvedValueOnce(template());
    renderPage();
    fireEvent.change(topicSelect(), { target: { value: 'com/acme/import' } });
    fireEvent.change(await screen.findByLabelText('Parameter value demo'), { target: { value: 'mine' } });

    fireEvent.change(topicSelect(), { target: { value: 'com/acme/export' } });
    await screen.findByText(/Load parameters from the last successful job on this topic\?/);
    expect(submitButton()).toBeDisabled();

    // Hidden template rows belong to the old topic's payload and cannot be carried over.
    fireEvent.click(screen.getByRole('button', { name: 'Keep mine' }));
    expect(await screen.findByText(/hidden or truncated values were not kept/)).toBeInTheDocument();
    expect(screen.queryByText(/Template: job-tpl/)).toBeNull();
    expect(screen.queryByLabelText('Parameter value apiToken')).toBeNull();

    vi.mocked(triggerJob).mockResolvedValue({
      jobId: 'new-2', topic: 'com/acme/export', replayed: false, message: 'ok',
    });
    fireEvent.change(screen.getByLabelText(/Why is this job being triggered/), { target: { value: 'after deploy' } });
    fireEvent.click(submitButton());

    await waitFor(() => expect(triggerJob).toHaveBeenCalled());
    const sent = vi.mocked(triggerJob).mock.calls[0][0];
    expect(sent.topic).toBe('com/acme/export');
    expect(sent.templateJobId).toBeUndefined();
    expect(sent.removeKeys).toEqual([]);
    expect(sent.params).toEqual({ demo: 'mine', delayMs: 5000, enabled: true });
  });

  it('renaming a template row removes the original server-side key on submit', async () => {
    vi.mocked(fetchTriggerTemplateByTopic).mockResolvedValueOnce(template());
    vi.mocked(triggerJob).mockResolvedValue({
      jobId: 'renamed-1', topic: 'com/acme/import', replayed: false, message: 'ok',
    });
    renderPage();
    fireEvent.change(topicSelect(), { target: { value: 'com/acme/import' } });
    await screen.findByLabelText('Parameter value demo');

    fireEvent.change(nameInputs()[0], { target: { value: 'target' } });
    fireEvent.change(screen.getByLabelText(/Why is this job being triggered/), { target: { value: 'rename' } });
    fireEvent.click(submitButton());

    await waitFor(() => expect(triggerJob).toHaveBeenCalled());
    const sent = vi.mocked(triggerJob).mock.calls[0][0];
    expect(sent.templateJobId).toBe('job-tpl-1234567890abcdef');
    expect(sent.params).toEqual({ target: 'real' });
    expect(sent.removeKeys).toEqual(['demo']);
  });

  it('removing a renamed template row still removes its original key', async () => {
    vi.mocked(fetchTriggerTemplateByTopic).mockResolvedValueOnce(template());
    vi.mocked(triggerJob).mockResolvedValue({
      jobId: 'removed-1', topic: 'com/acme/import', replayed: false, message: 'ok',
    });
    renderPage();
    fireEvent.change(topicSelect(), { target: { value: 'com/acme/import' } });
    await screen.findByLabelText('Parameter value demo');

    fireEvent.change(nameInputs()[0], { target: { value: 'target' } });
    fireEvent.click(screen.getByRole('button', { name: 'Remove parameter target' }));
    fireEvent.change(screen.getByLabelText(/Why is this job being triggered/), { target: { value: 'drop it' } });
    fireEvent.click(submitButton());

    await waitFor(() => expect(triggerJob).toHaveBeenCalled());
    expect(vi.mocked(triggerJob).mock.calls[0][0].params).toEqual({});
    expect(vi.mocked(triggerJob).mock.calls[0][0].removeKeys).toEqual(['demo']);
  });

  it('protects redacted and truncated template rows until the operator explicitly replaces them', async () => {
    vi.mocked(fetchTriggerTemplateByTopic).mockResolvedValueOnce(template({
      entries: [
        { key: 'demo', value: 'real', valueType: 'string', redacted: false, truncated: false },
        { key: 'big', value: 'abcdefghij…', valueType: 'string', redacted: false, truncated: true },
        { key: 'apiToken', value: '[REDACTED]', valueType: 'string', redacted: true, truncated: false },
      ],
    }));
    vi.mocked(triggerJob).mockResolvedValue({
      jobId: 'truncated-1', topic: 'com/acme/import', replayed: false, message: 'ok',
    });
    renderPage();
    fireEvent.change(topicSelect(), { target: { value: 'com/acme/import' } });
    await screen.findByLabelText('Parameter value demo');

    expect(screen.getByText('[TRUNCATED — kept from the template]')).toBeInTheDocument();
    expect(screen.getByText('[REDACTED — kept from the template]')).toBeInTheDocument();
    const names = nameInputs();
    expect(names[1]).toBeDisabled();
    expect(names[2]).toBeDisabled();
    expect(screen.getByLabelText(/Parameter type big/)).toBeDisabled();
    expect(screen.getByLabelText(/Parameter type apiToken/)).toBeDisabled();

    // Replacing the truncated row makes it editable; untouched hidden/truncated rows stay out
    // of the submission entirely (merged server-side from the raw template payload).
    fireEvent.click(screen.getAllByRole('button', { name: /Replace parameter/ })[0]);
    const big = screen.getByLabelText('Parameter value big');
    expect(big).toBeEnabled();
    fireEvent.change(big, { target: { value: 'full-value' } });
    fireEvent.change(screen.getByLabelText(/Why is this job being triggered/), { target: { value: 'replace big' } });
    fireEvent.click(submitButton());

    await waitFor(() => expect(triggerJob).toHaveBeenCalled());
    const sent = vi.mocked(triggerJob).mock.calls[0][0];
    expect(sent.params).toEqual({ big: 'full-value' });
    expect(sent.removeKeys).toEqual([]);
  });

  it('shows a pending state while the trigger request is in flight and refuses a short reason', async () => {
    vi.mocked(fetchTriggerTemplateByTopic).mockRejectedValueOnce(new ApiError(404, 'NO_SUCCESSFUL_JOB', 'none'));
    let resolveTrigger: (value: { jobId: string; topic: string; replayed: boolean; message: string }) => void = () => undefined;
    vi.mocked(triggerJob).mockReturnValue(new Promise((resolve) => { resolveTrigger = resolve; }));
    renderPage();
    fireEvent.change(topicSelect(), { target: { value: 'com/acme/import' } });
    await screen.findByText(/No successful job/);

    const reason = screen.getByLabelText(/Why is this job being triggered/) as HTMLTextAreaElement;
    expect(reason).toHaveAttribute('aria-invalid', 'false');
    expect(reason).toHaveAttribute('aria-describedby', 'ajm-trigger-reason-hint');
    expect(document.getElementById('ajm-trigger-reason-hint'))
      .toHaveTextContent('At least 3 characters. Recorded in the audit trail.');
    fireEvent.change(reason, { target: { value: 'ab' } });
    expect(reason).toHaveAttribute('aria-invalid', 'true');
    expect(submitButton()).toBeDisabled();
    fireEvent.change(reason, { target: { value: 'abc' } });
    expect(reason).toHaveAttribute('aria-invalid', 'false');
    fireEvent.click(submitButton());

    expect(await screen.findByRole('button', { name: 'Triggering…' })).toBeDisabled();
    resolveTrigger({ jobId: 'created-3', topic: 'com/acme/import', replayed: false, message: 'ok' });
    await waitFor(() => expect(onOpenJob).toHaveBeenCalledWith('created-3'));
  });

  it('clears the prefill hint when another topic is chosen', async () => {
    vi.mocked(fetchTriggerTemplateByTopic)
      .mockResolvedValueOnce(template())
      .mockRejectedValueOnce(new ApiError(404, 'NO_SUCCESSFUL_JOB', 'none'));
    renderPage();
    fireEvent.change(topicSelect(), { target: { value: 'com/acme/import' } });
    await screen.findByText(/Prefilled from last successful job/);

    fireEvent.change(topicSelect(), { target: { value: 'com/acme/export' } });
    await screen.findByText(/No successful job/);
    expect(screen.queryByText(/Prefilled from last successful job/)).toBeNull();

    // Clearing the topic leaves a blank hint and no pending prompt.
    fireEvent.change(topicSelect(), { target: { value: '' } });
    expect(screen.queryByText(/No successful job/)).toBeNull();
    expect(screen.queryByText(/Prefilled from last successful job/)).toBeNull();
    // The submit is blocked with no topic.
    expect(submitButton()).toBeDisabled();
  });
});
