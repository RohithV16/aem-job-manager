import { fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { Capabilities, Job } from '../api/types';
import { JobDetailPage } from '../components/JobDetailPage';

const capabilities: Capabilities = {
  role: 'admin', canView: true, canStop: true, canRetry: true, canRemove: true, canRequeue: true,
  canViewAudit: true, canPurgeAudit: true, readOnlyMode: false, writable: true,
};

function job(over: Partial<Job> = {}): Job {
  return {
    id: '2026/12/11/job-import-1',
    topic: 'com/acme/payments/import',
    topicLabel: 'Payments Import',
    vendorId: 'acme',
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
    stoppable: false,
    retryable: true,
    removable: true,
    requeueable: true,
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
    // The empty state carries its own way back, next to the bar's.
    fireEvent.click(within(screen.getByRole('status')).getByRole('button', { name: /Back to jobs/ }));
    expect(onBack).toHaveBeenCalled();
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

  it('reports a refresh in flight from the retry button', () => {
    renderDetail({ job: undefined, missing: true, busy: true });
    expect(screen.getByRole('button', { name: /Retrying…/ })).toBeDisabled();
  });
});

describe('the job header', () => {
  it('names the job by its label, with the topic beneath it', () => {
    renderDetail();
    expect(screen.getByRole('heading', { level: 1, name: 'Payments Import' })).toBeInTheDocument();
    expect(screen.getByText('com/acme/payments/import')).toBeInTheDocument();
    // The raw Sling state is shown only when it says something the bucket cannot.
    expect(screen.getByText('Sling · Error')).toBeInTheDocument();
    expect(screen.getByText('acme')).toBeInTheDocument();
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

  it('explains why a queue is not processing, with its numbers', () => {
    renderDetail({
      job: job({
        state: 'QUEUED',
        slingState: 'QUEUED',
        terminal: false,
        stoppable: true,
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
    expect(revokeObjectURL).toHaveBeenCalledWith('blob:log');
    vi.unstubAllGlobals();
  });

  it('explains a job with no log and no properties', () => {
    renderDetail({ job: job({ progressLog: [], properties: {} }) });
    fireEvent.click(screen.getByRole('tab', { name: /Logs/ }));
    expect(screen.getByRole('heading', { name: 'No progress log' })).toBeInTheDocument();

    fireEvent.click(screen.getByRole('tab', { name: /Properties/ }));
    expect(screen.getByRole('heading', { name: 'No properties' })).toBeInTheDocument();
  });

  it('lists the properties in a readable order', () => {
    renderDetail();
    fireEvent.click(screen.getByRole('tab', { name: /Properties/ }));
    const rows = within(screen.getByRole('tabpanel')).getAllByRole('row');
    expect(rows.map((row) => row.querySelector('th')?.textContent)).toEqual(['jcr:path', 'result']);
  });
});

describe('the actions the server allows', () => {
  it('renders one button per allowed action and names what is blocked', () => {
    const onAction = vi.fn();
    renderDetail({ onAction });
    expect(screen.getByRole('button', { name: 'Retry' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Requeue' })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Remove' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Stop' })).toBeNull();

    // The blocked action is not silently missing: it is named, with the reason.
    const note = screen.getByText(/does not allow this action|unavailable/i);
    expect(note).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    expect(onAction).toHaveBeenCalledWith(expect.objectContaining({ id: '2026/12/11/job-import-1' }), 'RETRY');
  });

  it('summarises several blocked actions with a count and keeps every reason in the tooltip', () => {
    renderDetail({
      capabilities: { ...capabilities, canRetry: false, canRequeue: false, canRemove: false },
    });
    // Five actions are unavailable for two different reasons, so a single reason label would be
    // a half-truth: the note counts them and the tooltip spells each one out.
    const note = screen.getByText(/actions unavailable/);
    expect(note).toHaveTextContent('5 actions unavailable');
    expect(note).toHaveAttribute('title', expect.stringContaining('The job state does not allow this action'));
    expect(note).toHaveAttribute('title', expect.stringContaining('Your role is too low for this action'));
    expect(note).toHaveAttribute('data-blocked-actions', 'STOP,RETRY,REQUEUE,SCHEDULE,REMOVE');
    expect(screen.queryByRole('button', { name: 'Retry' })).toBeNull();
  });

  it('offers no action buttons to a read-only console and says why', () => {
    renderDetail({ capabilities: { ...capabilities, writable: false, readOnlyMode: true, canRetry: false, canRequeue: false, canRemove: false } });
    expect(screen.queryByRole('button', { name: 'Retry' })).toBeNull();
    // A frozen console is not a role problem: the note says read-only, not "your role is too low".
    const note = screen.getByText(/actions unavailable/);
    expect(note).toHaveAttribute('title', expect.stringContaining('The console is in read-only mode'));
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
