import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { ActionReason, Capabilities, Job } from '../api/types';
import { JobDetailPage } from '../components/JobDetailPage';

const capabilities: Capabilities = {
  role: 'admin', canView: true, canStop: true, canRetry: true, canRemove: true, canRequeue: true,
  canViewAudit: true, readOnlyMode: false, writable: true,
};

function job(over: Partial<Job> = {}): Job {
  return {
    id: '2026/12/11/job-import-1',
    topic: 'com/acme/payments/import',
    topicLabel: 'Payments Import',
    state: 'FAILED',
    slingState: 'ERROR',
    created: '2026-12-11T09:00:00Z',
    started: '2026-12-11T09:00:12Z',
    finished: '2026-12-11T09:03:00Z',
    durationMs: 168_000,
    progressStep: 1,
    progressSteps: 4,
    progressPercent: 25,
    queue: 'payments',
    resultMessage: '2 records were rejected by the vendor.',
    retryCount: 1,
    numberOfRetries: 3,
    terminal: true,
    allowedActions: ['RETRY', 'REQUEUE', 'REMOVE'],
    blockedReasons: { STOP: 'STATE_NOT_STOPPABLE' },
    phases: [
      { number: 1, message: 'Payload received', detail: 'Payload received', status: 'COMPLETED' },
      { number: 2, message: 'Schema validation failed', detail: 'Schema validation', status: 'FAILED' },
    ],
    progressLog: ['[09:00:12] Phase 1: payload received', '[09:03:00] ERROR: 2 records rejected'],
    properties: { 'jcr:path': '/var/eventing/jobs/x', result: 'ERROR' },
    ...over,
  };
}

function renderDetail(over: Partial<Parameters<typeof JobDetailPage>[0]> = {}) {
  const props = {
    jobId: '2026/12/11/job-import-1',
    job: job(),
    loading: false,
    capabilities,
    onBack: vi.fn(),
    onOpenJob: vi.fn(),
    onAction: vi.fn(),
    onRefresh: vi.fn(),
    onNotify: vi.fn(),
    ...over,
  };
  return { props, ...render(<JobDetailPage {...props} />) };
}

afterEach(() => {
  document.title = '';
  document.body.innerHTML = '';
});

describe('the states a detail can be in', () => {
  it('says nothing about a job until the request answers', () => {
    renderDetail({ job: undefined, loading: true });
    expect(screen.getByText('Loading job…')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Refreshing job' })).toBeDisabled();
  });

  it('explains that a linked job is gone, and offers the way back', () => {
    const onBack = vi.fn();
    renderDetail({ job: undefined, missing: true, onBack });
    expect(screen.getByRole('heading', { name: 'This job is no longer available' })).toBeInTheDocument();
    expect(screen.getByText(/Nothing in the job history matches/)).toBeInTheDocument();
    // The empty state carries its own way back as a sibling of the live status message, next to
    // the bar's back control.
    const empty = screen.getByRole('status').closest('.ajm-empty') as HTMLElement;
    fireEvent.click(within(empty).getByRole('button', { name: /Back to jobs/ }));
    expect(onBack).toHaveBeenCalled();
  });

  it('renders no missing or error state while the detail is still absent but not settled', () => {
    const { container } = renderDetail({ job: undefined, loading: false, missing: false });
    expect(container.querySelector('h1')).toBeNull();
  });

  it('carries the server’s message into the missing state', () => {
    renderDetail({ job: undefined, missing: true, error: 'Sling returned 404' });
    expect(screen.getByText(/\(Sling returned 404\)/)).toBeInTheDocument();
  });

  it('shows a refresh error beside the job it could not refresh', () => {
    renderDetail({ error: 'The detail query timed out.' });
    expect(screen.getByRole('alert')).toHaveTextContent('The detail query timed out.');
    // The job itself is still on screen: a failed refresh is not a failed page.
    expect(screen.getByRole('heading', { name: 'Payments Import' })).toBeInTheDocument();
  });

  it('distinguishes a failed detail load from a removed job', () => {
    const onBack = vi.fn();
    const onRefresh = vi.fn();
    renderDetail({ job: undefined, missing: false, error: 'HTTP 503', onBack, onRefresh });
    expect(screen.getByRole('heading', { name: 'Job details could not be loaded' })).toBeInTheDocument();
    expect(screen.getByText('HTTP 503')).toBeInTheDocument();
    fireEvent.click(screen.getAllByRole('button', { name: /Retry/ })[0]);
    expect(onRefresh).toHaveBeenCalled();
    const empty = screen.getByRole('status').closest('.ajm-empty') as HTMLElement;
    fireEvent.click(within(empty).getByRole('button', { name: /Back to jobs/ }));
    expect(onBack).toHaveBeenCalled();
  });

  it('reports a refresh in flight from the retry button', () => {
    renderDetail({ job: undefined, missing: true, busy: true });
    expect(screen.getByRole('button', { name: /Retrying…/ })).toBeDisabled();
  });
});

describe('the job header', () => {
  it('names the job by its label, with the topic beneath it', () => {
    renderDetail();
    expect(screen.getByRole('heading', { level: 1, name: 'Payments Import' })).toBeInTheDocument();
    const topic = screen.getByText('com/acme/payments/import');
    expect(topic).toBeInTheDocument();
    expect(topic).toHaveClass('ajm-jobdetail__topic');
    // The raw Sling state is shown only when it says something the bucket cannot.
    expect(screen.getByText('Sling · Error')).toBeInTheDocument();
  });

  it('offers the lineage links and follows them inside the console', () => {
    const onOpenJob = vi.fn();
    renderDetail({
      job: job({
        requeuedFrom: '2026/12/10/job-import-0',
        requeuedBy: 'admin',
        requeuedAt: '2026-12-11T09:05:00Z',
        rootJobId: '2026/12/09/job-import-root',
        requeuedAs: '2026/12/11/job-import-2',
      }),
      onOpenJob,
    });

    const lineage = screen.getByText(/Requeued from/).closest('p') as HTMLElement;
    expect(lineage).toHaveTextContent('by admin');
    expect(lineage).toHaveTextContent('root');
    // The original, the root and the clone are all links into the console.
    const links = within(lineage).getAllByRole('button');
    expect(links).toHaveLength(2);
    fireEvent.click(links[0]);
    expect(onOpenJob).toHaveBeenCalledWith('2026/12/10/job-import-0');

    fireEvent.click(within(screen.getByText(/Requeued as/).closest('p') as HTMLElement).getByRole('button'));
    expect(onOpenJob).toHaveBeenCalledWith('2026/12/11/job-import-2');

    // The root link is the third way back along the lineage.
    fireEvent.click(links[1]);
    expect(onOpenJob).toHaveBeenCalledWith('2026/12/09/job-import-root');
  });

  it('shows the assigned instance only when it differs from the instance that created the job', () => {
    const { rerender } = renderDetail({
      job: job({ createdInstance: 'author-1', targetInstance: 'author-2' }),
    });
    let instances = document.querySelector('[data-instances]') as HTMLElement;
    expect(instances).toHaveTextContent('Created on author-1');
    expect(instances).toHaveTextContent('Assigned to author-2');

    rerender(
      <JobDetailPage
        jobId="2026/12/11/job-import-1"
        job={job({ createdInstance: 'author-1', targetInstance: 'author-1' })}
        loading={false}
        capabilities={capabilities}
        onBack={vi.fn()}
        onOpenJob={vi.fn()}
        onAction={vi.fn()}
        onRefresh={vi.fn()}
        onNotify={vi.fn()}
      />,
    );
    instances = document.querySelector('[data-instances]') as HTMLElement;
    expect(instances).toHaveTextContent('Created on author-1');
    expect(instances).not.toHaveTextContent('Assigned to');
    expect(instances).not.toHaveTextContent('Not assigned');

    rerender(
      <JobDetailPage
        jobId="2026/12/11/job-import-1"
        job={job({ createdInstance: 'author-1', targetInstance: undefined })}
        loading={false}
        capabilities={capabilities}
        onBack={vi.fn()}
        onOpenJob={vi.fn()}
        onAction={vi.fn()}
        onRefresh={vi.fn()}
        onNotify={vi.fn()}
      />,
    );
    instances = document.querySelector('[data-instances]') as HTMLElement;
    expect(instances).toHaveTextContent('Not assigned to a target instance');
  });

  it('copies the job id and confirms it', async () => {
    const writeText = vi.fn().mockResolvedValue(undefined);
    vi.stubGlobal('navigator', { ...navigator, clipboard: { writeText } });
    const onNotify = vi.fn();
    renderDetail({ onNotify });

    fireEvent.click(screen.getByTitle(/^Copy job id/));
    await waitFor(() => expect(onNotify).toHaveBeenCalledWith('success', 'Job id copied'));
    expect(writeText).toHaveBeenCalledWith('2026/12/11/job-import-1');
    vi.unstubAllGlobals();
  });

  it('reports a copy that the browser refused', async () => {
    const writeText = vi.fn().mockRejectedValue(new Error('denied'));
    vi.stubGlobal('navigator', { ...navigator, clipboard: { writeText } });
    const onNotify = vi.fn();
    renderDetail({ onNotify });

    fireEvent.click(screen.getByTitle(/^Copy job id/));
    await waitFor(() => expect(onNotify).toHaveBeenCalledWith('error', 'Could not copy job id'));
    vi.unstubAllGlobals();
  });

  it('reports a copy that the browser cannot perform when navigator.clipboard is undefined', async () => {
    vi.stubGlobal('navigator', { ...navigator, clipboard: undefined });
    const onNotify = vi.fn();
    renderDetail({ onNotify });
    fireEvent.click(screen.getByTitle(/^Copy job id/));
    await waitFor(() => expect(onNotify).toHaveBeenCalledWith('error', 'Could not copy job id'));
    vi.unstubAllGlobals();
  });

  it('explains why a queue is not processing, with its numbers', () => {
    renderDetail({
      job: job({
        state: 'QUEUED',
        slingState: 'QUEUED',
        terminal: false,
        queueState: {
          name: 'payments', suspended: true, topics: ['com/acme/payments/import'], pending: 4,
          active: 0, noHandler: false, maxParallel: 2, maxRetries: 3, retryDelayMs: 1000,
          explanation: 'The queue was paused during a vendor incident.',
        },
        targetInstance: 'author-2',
      }),
    });
    const banner = screen.getByRole('status');
    expect(within(banner).getByText('Not processing now')).toBeInTheDocument();
    expect(within(banner).getByText(/The queue was paused during a vendor incident/)).toBeInTheDocument();
    expect(within(banner).getByText(/Queue payments · 4 pending · 0 active/)).toBeInTheDocument();
    expect(within(banner).getByText(/max 2 parallel/)).toBeInTheDocument();
    expect(within(banner).getByText(/3 retries/)).toBeInTheDocument();
    expect(within(banner).getByText(/assigned to author-2/)).toBeInTheDocument();
  });

  it('does not tell a finished job that it is waiting to be processed', () => {
    // The API sends a queue explanation for terminal jobs too. Saying "Not processing now /
    // waiting behind N jobs" about a job that already finished reads as a live queue problem.
    renderDetail({
      job: job({
        state: 'SUCCEEDED',
        slingState: 'SUCCEEDED',
        terminal: true,
        queueState: {
          name: 'demo jobs', suspended: false, topics: ['com/rohithaem/demo/*'], pending: 5,
          active: 2, noHandler: false, maxParallel: 2, maxRetries: 10, retryDelayMs: 1000,
          explanation: 'Waiting behind 5 other jobs in the queue.',
        },
      }),
    });
    expect(screen.queryByRole('status')).not.toBeInTheDocument();
    expect(screen.queryByText(/Waiting behind/)).not.toBeInTheDocument();
  });

  it('does not tell a running job that it is waiting to be processed', () => {
    // A queue with other pending jobs used to put "Not processing now / Waiting behind N other
    // jobs" over a job whose own state is ACTIVE — a contradiction on the same screen.
    renderDetail({
      job: job({
        state: 'ACTIVE',
        slingState: 'ACTIVE',
        terminal: false,
        queueState: {
          name: 'demo hangs', suspended: false, topics: ['com/rohithaem/demo/hang'], pending: 8,
          active: 2, noHandler: false, maxParallel: 1, maxRetries: 10, retryDelayMs: 1000,
          explanation: 'Waiting behind 8 other jobs in the queue.',
        },
      }),
    });
    expect(screen.queryByRole('status')).not.toBeInTheDocument();
    expect(screen.queryByText(/Waiting behind/)).not.toBeInTheDocument();
  });

  it('does not raise a queue banner when the queue is healthy', () => {
    renderDetail({
      job: job({
        queueState: {
          name: 'payments', suspended: false, topics: [], pending: 0, active: 0, noHandler: false,
          maxParallel: 2, maxRetries: 3, retryDelayMs: 1000, explanation: null,
        },
      }),
    });
    expect(screen.queryByText('Not processing now')).toBeNull();
  });
});

describe('the progress and metadata', () => {
  it('counts the steps when the job reports them', () => {
    renderDetail();
    expect(screen.getByText('1 of 4 steps')).toBeInTheDocument();
    expect(screen.getByRole('progressbar', { name: 'Job progress' })).toBeInTheDocument();
  });

  it('says an active job reports no step count rather than inventing zero', () => {
    renderDetail({ job: job({ state: 'ACTIVE', terminal: false, progressStep: 0, progressSteps: 0, progressPercent: undefined }) });
    expect(screen.getByText('No step count reported by this job')).toBeInTheDocument();
  });

  it('lists the metadata the operator acts on', () => {
    renderDetail();
    const side = screen.getByRole('complementary', { name: 'Job metadata' });
    expect(within(side).getByText('payments')).toBeInTheDocument();
    expect(within(side).getByText('1 of 3')).toBeInTheDocument();
    expect(within(side).getByText('25%')).toBeInTheDocument();
    expect(within(side).getByText('Failed')).toBeInTheDocument();
    expect(within(side).getByRole('heading', { name: 'Result' })).toBeInTheDocument();
  });

  it('shows a dash for a percentage the job did not report', () => {
    renderDetail({ job: job({ progressPercent: undefined }) });
    const side = screen.getByRole('complementary', { name: 'Job metadata' });
    const progress = within(side).getByText('Progress').closest('div');
    expect(progress).toHaveTextContent('—');
  });
});

describe('the detail tabs', () => {
  it('opens on the phases and counts what is in each tab', () => {
    renderDetail();
    expect(screen.getByRole('tab', { name: /Phases/ })).toHaveAttribute('aria-selected', 'true');
    expect(screen.getByRole('tab', { name: /Phases/ })).toHaveTextContent('2');
    expect(screen.getByRole('tab', { name: /Logs/ })).toHaveTextContent('2');
    expect(screen.getByRole('tab', { name: /Properties/ })).toHaveTextContent('2');
    expect(screen.getByRole('tabpanel')).toBeInTheDocument();
  });

  it('renders each phase with its status in words, not a constant', () => {
    renderDetail();
    expect(screen.getByText('Payload received')).toBeInTheDocument();
    expect(screen.getByText('Schema validation failed')).toBeInTheDocument();
    expect(screen.getByText('completed')).toBeInTheDocument();
    expect(screen.getByText('failed')).toBeInTheDocument();
  });

  it('explains an empty phase list', () => {
    renderDetail({ job: job({ phases: [] }) });
    expect(screen.getByRole('heading', { name: 'No phases recorded' })).toBeInTheDocument();
  });

  it('shows the progress log with a copy and a download', () => {
    vi.useFakeTimers();
    try {
    renderDetail();
    fireEvent.click(screen.getByRole('tab', { name: /Logs/ }));
    expect(screen.getByRole('tab', { name: /Logs/ })).toHaveAttribute('aria-selected', 'true');
    expect(screen.getByText(/Phase 1: payload received/, { selector: 'pre' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /Download log/ })).toBeInTheDocument();

    const createObjectURL = vi.fn(() => 'blob:log');
    const revokeObjectURL = vi.fn();
    vi.stubGlobal('URL', { ...URL, createObjectURL, revokeObjectURL });
    // jsdom has no download behaviour; the click is what the component promises.
    const click = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => undefined);
    fireEvent.click(screen.getByRole('button', { name: /Download log/ }));
    expect(click).toHaveBeenCalled();
    click.mockRestore();
    expect(createObjectURL).toHaveBeenCalledWith(expect.any(Blob));
    // the blob URL must stay alive long enough for Safari/Firefox to start the download.
    expect(revokeObjectURL).not.toHaveBeenCalled();
    vi.advanceTimersByTime(1000);
    expect(revokeObjectURL).toHaveBeenCalledWith('blob:log');
    vi.unstubAllGlobals();
    } finally {
      vi.useRealTimers();
    }
  });

  it('explains a job with no log and no properties', () => {
    renderDetail({ job: job({ progressLog: [], properties: {} }) });
    fireEvent.click(screen.getByRole('tab', { name: /Logs/ }));
    expect(screen.getByRole('heading', { name: 'No progress log' })).toBeInTheDocument();

    fireEvent.click(screen.getByRole('tab', { name: /Properties/ }));
    expect(screen.getByRole('heading', { name: 'No properties' })).toBeInTheDocument();
  });

  it('moves between tabs with the arrow keys, wrapping at the ends', () => {
    renderDetail();
    const phases = screen.getByRole('tab', { name: /Phases/ });
    const logs = screen.getByRole('tab', { name: /Logs/ });
    const properties = screen.getByRole('tab', { name: /Properties/ });

    fireEvent.keyDown(phases, { key: 'ArrowRight' });
    expect(logs).toHaveAttribute('aria-selected', 'true');
    expect(logs).toHaveFocus();

    fireEvent.keyDown(logs, { key: 'ArrowRight' });
    expect(properties).toHaveAttribute('aria-selected', 'true');
    expect(properties).toHaveFocus();

    // Past the last tab wraps to the first, and Home/End jump straight there.
    fireEvent.keyDown(properties, { key: 'ArrowRight' });
    expect(phases).toHaveAttribute('aria-selected', 'true');

    fireEvent.keyDown(phases, { key: 'End' });
    expect(properties).toHaveAttribute('aria-selected', 'true');
    expect(properties).toHaveFocus();

    fireEvent.keyDown(properties, { key: 'Home' });
    expect(phases).toHaveAttribute('aria-selected', 'true');

    fireEvent.keyDown(phases, { key: 'ArrowLeft' });
    expect(properties).toHaveAttribute('aria-selected', 'true');

    // Keys the tablist does not own leave the selection alone.
    fireEvent.keyDown(properties, { key: 'Enter' });
    expect(properties).toHaveAttribute('aria-selected', 'true');
  });

  it('copies the whole progress log', async () => {
    const writeText = vi.fn().mockResolvedValue(undefined);
    vi.stubGlobal('navigator', { ...navigator, clipboard: { writeText } });
    const onNotify = vi.fn();
    try {
      renderDetail({ onNotify });
      fireEvent.click(screen.getByRole('tab', { name: /Logs/ }));
      fireEvent.click(screen.getByRole('button', { name: /Copy log/ }));
      expect(writeText).toHaveBeenCalledWith(
        '[09:00:12] Phase 1: payload received\n[09:03:00] ERROR: 2 records rejected',
      );
      await waitFor(() => expect(onNotify).toHaveBeenCalledWith('success', 'Log copied'));
    } finally {
      vi.unstubAllGlobals();
    }
  });

  it('lists the properties in a readable order', () => {
    renderDetail();
    fireEvent.click(screen.getByRole('tab', { name: /Properties/ }));
    const rows = within(screen.getByRole('tabpanel')).getAllByRole('row');
    expect(rows.map((row) => row.querySelector('th')?.textContent)).toEqual(['jcr:path', 'result']);
  });
});

describe('the actions the server allows', () => {
  it('spreads every applicable action inline with Retry leading and Remove last', () => {
    const onAction = vi.fn();
    renderDetail({ onAction });
    const retry = screen.getByRole('button', { name: 'Retry' });
    expect(retry).toHaveClass('ajm-button--primary');
    expect(retry).toHaveAttribute('data-primary', 'true');
    const requeue = screen.getByRole('button', { name: 'Requeue' });
    expect(requeue).toHaveClass('ajm-button--secondary');

    // Remove is visible inline, keeps its name and confirm, and stays the quiet danger action.
    const remove = screen.getByRole('button', { name: 'Remove' });
    expect(remove).toHaveClass('ajm-button--danger-ghost');
    expect(remove.closest('.ajm-jobdetail__bar-actions')).not.toBeNull();
    expect(document.querySelector('.ajm-jobdetail__more')).toBeNull();
    expect(screen.queryByRole('button', { name: /More/ })).toBeNull();

    // Exactly one filled action in the header, and it is the one that fixes a failure.
    const filled = Array.from(document.querySelectorAll('.ajm-jobdetail__bar-actions .ajm-button'))
      .filter((node) => node.className.includes('ajm-button--primary'));
    expect(filled).toHaveLength(1);
    // Every applicable action is inline in the bar, in primary-first / destructive-last order.
    const actionNames = Array.from(document.querySelectorAll('.ajm-jobdetail__bar-actions [data-action]'))
      .map((node) => node.getAttribute('data-action'));
    expect(actionNames).toEqual(['RETRY', 'REQUEUE', 'REMOVE']);

    fireEvent.click(retry);
    expect(onAction).toHaveBeenCalledWith(expect.objectContaining({ id: '2026/12/11/job-import-1' }), 'RETRY');
    fireEvent.click(requeue);
    expect(onAction).toHaveBeenCalledWith(expect.objectContaining({ id: '2026/12/11/job-import-1' }), 'REQUEUE');
    fireEvent.click(remove);
    expect(onAction).toHaveBeenCalledWith(expect.objectContaining({ id: '2026/12/11/job-import-1' }), 'REMOVE');
  });

  it('shows only Remove inline when it is the only applicable action', () => {
    renderDetail({
      job: job({
        allowedActions: ['REMOVE'],
        blockedReasons: { STOP: 'STATE_NOT_STOPPABLE', RETRY: 'RETRIES_EXHAUSTED', REQUEUE: 'TERMINAL' },
      }),
    });
    expect(screen.getByRole('button', { name: 'Remove' })).toHaveClass('ajm-button--danger-ghost');
    expect(screen.queryByRole('button', { name: 'Retry' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Requeue' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Stop' })).toBeNull();
    expect(document.querySelector('.ajm-jobdetail__more')).toBeNull();
  });

  it('shows only applicable verbs and never renders refused ones or a More menu', () => {
    renderDetail();
    // The failed job offers Retry/Requeue/Remove; Stop is refused by its terminal state and is
    // simply not rendered, without a hidden overflow menu or refusal copy.
    expect(screen.queryByRole('button', { name: 'Stop' })).toBeNull();
    expect(screen.queryByText(/does not allow this action/i)).toBeNull();
    expect(screen.queryByText(/Stop isn't available/)).toBeNull();
    expect(screen.queryByText(/Schedule/)).toBeNull();
    expect(document.querySelector('.ajm-jobdetail__more')).toBeNull();
    expect(screen.getByRole('button', { name: 'Retry' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Requeue' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Remove' })).toBeInTheDocument();
  });

  it('keeps Stop as the leading action while a job is still running', () => {
    renderDetail({
      job: job({
        state: 'ACTIVE',
        slingState: 'ACTIVE',
        terminal: false,
        allowedActions: ['STOP'],
        blockedReasons: { RETRY: 'STATE_NOT_STOPPABLE', REQUEUE: 'TERMINAL', REMOVE: 'TERMINAL' },
      }),
    });
    const stop = screen.getByRole('button', { name: 'Stop' });
    expect(stop).toHaveClass('ajm-button--danger');
    expect(stop).toHaveAttribute('data-primary', 'true');
    expect(screen.queryByRole('button', { name: 'Retry' })).toBeNull();
  });

  it('hides actions the role refuses and explains the empty bar', () => {
    renderDetail({
      capabilities: { ...capabilities, canRetry: false, canRequeue: false, canRemove: false },
    });
    expect(screen.queryByRole('button', { name: 'Retry' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Requeue' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Remove' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Stop' })).toBeNull();
    expect(screen.queryByText(/isn't available/)).toBeNull();
    expect(document.querySelector('.ajm-jobdetail__more')).toBeNull();
    const notice = document.querySelector('[data-actions-unavailable]') as HTMLElement;
    expect(notice).toHaveAttribute('data-actions-unavailable', 'blocked');
    expect(notice).toHaveTextContent('No actions available for this job');
  });

  it('offers no action buttons to a read-only console and says why', () => {
    renderDetail({ capabilities: { ...capabilities, writable: false, readOnlyMode: true, canRetry: false, canRequeue: false, canRemove: false } });
    expect(screen.queryByRole('button', { name: 'Retry' })).toBeNull();
    expect(screen.queryByText(/console is in read-only mode/)).toBeNull();
    expect(screen.queryByText(/role is too low/)).toBeNull();
    expect(document.querySelector('.ajm-jobdetail__more')).toBeNull();
    // Stop is still refused by the job's state, so the bar names no single cause.
    expect(screen.getByText('No actions available for this job')).toBeInTheDocument();
  });

  it('names a single shared block reason in the notice pill with a tooltip', () => {
    const blockedReasons = {
      STOP: 'OOTB_PROTECTED' as const,
      RETRY: 'OOTB_PROTECTED' as const,
      REQUEUE: 'OOTB_PROTECTED' as const,
      REMOVE: 'OOTB_PROTECTED' as const,
    };
    const { unmount } = renderDetail({
      job: job({ allowedActions: [], blockedReasons }),
    });
    const notice = screen.getByText('Protected topic — actions unavailable');
    expect(notice).toBeInTheDocument();
    expect(notice).toHaveAttribute('title', expect.stringContaining('topicPrefixes'));
    unmount();

    renderDetail({
      job: job({
        allowedActions: [],
        blockedReasons: {
          STOP: 'TOPIC_NOT_PERMITTED',
          RETRY: 'TOPIC_NOT_PERMITTED',
          REQUEUE: 'TOPIC_NOT_PERMITTED',
          REMOVE: 'TOPIC_NOT_PERMITTED',
        },
      }),
    });
    expect(screen.getByText('Outside your topic scope — actions unavailable')).toBeInTheDocument();
  });

  it('never renders a refused verb for any refusal reason', () => {
    const cases: ActionReason[] = [
      'TERMINAL', 'RETRIES_EXHAUSTED', 'OOTB_PROTECTED', 'ACTION_DISABLED', 'RERUN_NOT_ALLOWED',
      'QUEUE_SUSPENDED', 'UNKNOWN_STATE', 'NOT_FOUND', 'TOPIC_NOT_PERMITTED',
    ];
    for (const reason of cases) {
      const { unmount } = renderDetail({
        job: job({ allowedActions: ['RETRY'], blockedReasons: { STOP: reason } }),
      });
      expect(screen.getByRole('button', { name: 'Retry' })).toBeInTheDocument();
      expect(screen.queryByRole('button', { name: 'Stop' })).toBeNull();
      expect(screen.queryByText(/Stop isn't available/)).toBeNull();
      expect(document.querySelector('.ajm-jobdetail__more')).toBeNull();
      unmount();
    }
  });

 it('offers pin, trigger-similar and related-topic actions', () => {
    const onTogglePin = vi.fn();
    const onTriggerSimilar = vi.fn();
    const onShowTopicJobs = vi.fn();
    const { unmount } = renderDetail({ onTogglePin, onTriggerSimilar, onShowTopicJobs, pinned: false });

    fireEvent.click(screen.getByRole('button', { name: 'Pin Payments Import' }));
    expect(onTogglePin).toHaveBeenCalledWith(expect.objectContaining({ id: '2026/12/11/job-import-1' }));

    fireEvent.click(screen.getByRole('button', { name: /Trigger new job with same params/ }));
    expect(onTriggerSimilar).toHaveBeenCalledWith('2026/12/11/job-import-1');

    fireEvent.click(screen.getByRole('button', { name: 'Recent jobs on this topic' }));
    expect(onShowTopicJobs).toHaveBeenCalledWith('com/acme/payments/import', false);
    fireEvent.click(screen.getByRole('button', { name: 'Last successful run on this topic' }));
    expect(onShowTopicJobs).toHaveBeenLastCalledWith('com/acme/payments/import', true);
    unmount();

    // Already pinned: the control is the unpin affordance and still reports through the same prop.
    renderDetail({ onTogglePin, pinned: true });
    const unpin = screen.getByRole('button', { name: 'Unpin Payments Import' });
    fireEvent.click(unpin);
    expect(onTogglePin).toHaveBeenCalledTimes(2);
  });

  it('deduplicates phase messages across every PhaseLog separator', () => {
    renderDetail({
      job: job({
        phases: [
          { number: 1, message: 'Phase 1: Payload received', detail: 'Payload received', status: 'COMPLETED' },
          { number: 2, message: 'Phase 2 - Schema validation', detail: 'Schema validation', status: 'PENDING' },
          { number: 3, message: 'Phase 3 \u2013 Records applied', detail: 'Records applied', status: 'PENDING' },
          { number: 4, message: 'Phase 4 \u2014 Replication', detail: 'Replication', status: 'FAILED' },
          { number: 5, message: 'Phase 5 Whitespace', detail: 'Whitespace', status: 'PENDING' },
          { number: 6, message: 'Phase 6: Different detail', detail: 'Records applied', status: 'COMPLETED' },
        ],
      }),
    });
    const messages = Array.from(document.querySelectorAll('.ajm-phase-card__message'))
      .map((node) => node.textContent);
    expect(messages).toEqual(['Phase 6: Different detail']);
    expect(screen.getByText('Schema validation')).toBeInTheDocument();
    expect(screen.getByText('Replication')).toBeInTheDocument();
  });

  it('names an unnamed phase by its step number', () => {
    renderDetail({
      job: job({
        phases: [{ number: 3, message: '', detail: '', status: 'PENDING' }],
      }),
    });
    expect(screen.getByText('Step 3')).toBeInTheDocument();
  });

  it('hides Stop when a non-terminal queued job refuses it by state', () => {
    renderDetail({
      job: job({
        state: 'QUEUED', terminal: false,
        allowedActions: ['RETRY'], blockedReasons: { STOP: 'STATE_NOT_STOPPABLE' },
      }),
    });
    expect(screen.getByRole('button', { name: 'Retry' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Stop' })).toBeNull();
    expect(screen.queryByText(/Stop isn't available/)).toBeNull();
    expect(document.querySelector('.ajm-jobdetail__more')).toBeNull();
  });

  it('names the read-only mode in the bar when the whole row is frozen', () => {
    renderDetail({
      capabilities: {
        ...capabilities,
        canStop: false, canRetry: false, canRequeue: false, canRemove: false,
        writable: false, readOnlyMode: true,
      },
    });
    // Every verb refused for the same reason: the bar says which one with no action buttons.
    const notice = document.querySelector('[data-actions-unavailable]') as HTMLElement;
    expect(notice).toHaveAttribute('data-actions-unavailable', 'read-only');
    expect(notice).toHaveTextContent('Read-only mode — actions unavailable');
    expect(screen.queryByRole('button', { name: 'Stop' })).toBeNull();
    expect(document.querySelector('.ajm-jobdetail__more')).toBeNull();
  });

  it('still shows the read-only notice when Trigger new job with same params is wired', () => {
    renderDetail({
      onTriggerSimilar: vi.fn(),
      capabilities: {
        ...capabilities,
        canStop: false, canRetry: false, canRequeue: false, canRemove: false,
        writable: false, readOnlyMode: true,
      },
    });

    expect(document.querySelector('[data-actions-unavailable]'))
      .toHaveTextContent('Read-only mode — actions unavailable');
    expect(screen.getByRole('button', { name: /Trigger new job with same params/ }))
      .toBeInTheDocument();
  });
});

describe('leaving the page', () => {
  it('goes back with the Back button, which is focused on arrival', async () => {
    const onBack = vi.fn();
    renderDetail({ onBack });
    const back = screen.getByRole('button', { name: /Back to jobs/ });
    await waitFor(() => expect(back).toHaveFocus());
    fireEvent.click(back);
    expect(onBack).toHaveBeenCalled();
  });

  it('goes back on Escape, but not while a confirm dialog is open', () => {
    const onBack = vi.fn();
    const { unmount } = renderDetail({ onBack });
    fireEvent.keyDown(document, { key: 'Escape' });
    expect(onBack).toHaveBeenCalledTimes(1);
    unmount();

    const modal = document.createElement('div');
    modal.className = 'ajm-modal';
    modal.setAttribute('role', 'dialog');
    modal.setAttribute('aria-modal', 'true');
    document.body.appendChild(modal);
    renderDetail({ onBack });
    fireEvent.keyDown(document, { key: 'Escape' });
    expect(onBack).toHaveBeenCalledTimes(1);
    modal.remove();
  });

  it('leaves Escape alone when the command palette is open over the detail', () => {
    const onBack = vi.fn();
    renderDetail({ onBack });
    const palette = document.createElement('div');
    palette.setAttribute('role', 'dialog');
    palette.setAttribute('aria-modal', 'true');
    palette.setAttribute('data-ajm-palette', '');
    document.body.appendChild(palette);

    fireEvent.keyDown(document, { key: 'Escape' });
    expect(onBack).not.toHaveBeenCalled();
    palette.remove();
  });

  it('leaves Escape alone when the job popup panel is open around the embedded page', () => {
    const onBack = vi.fn();
    const panel = document.createElement('div');
    panel.className = 'ajm-dialog__panel';
    panel.setAttribute('role', 'dialog');
    panel.setAttribute('aria-modal', 'true');
    document.body.appendChild(panel);
    renderDetail({ onBack, embedded: true });
    fireEvent.keyDown(document, { key: 'Escape' });
    expect(onBack).not.toHaveBeenCalled();
    panel.remove();
  });

  it('renders no More disclosure in the action bar', () => {
    const { container } = renderDetail();
    expect(container.querySelector('details.ajm-jobdetail__more')).toBeNull();
    expect(screen.queryByText('More')).toBeNull();
  });

  it('titles the document after the job, and puts the list title back', () => {
    document.title = 'Jobs · AEM Job Manager';
    const { unmount } = renderDetail();
    expect(document.title).toBe('Payments Import · AEM Job Manager');
    unmount();
    expect(document.title).toBe('Jobs · AEM Job Manager');
  });

  it('titles a missing job as unavailable instead of reusing the list title', () => {
    renderDetail({ job: undefined, missing: true });
    expect(document.title).toBe('Job not available · AEM Job Manager');
  });
});