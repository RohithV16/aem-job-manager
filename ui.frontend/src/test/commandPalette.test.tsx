import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import type { Job } from '../api/types';
import { CommandPalette } from '../components/CommandPalette';
import type { PaletteEntry } from '../lib/palette';

/**
 * The palette is a combobox that owns its listbox: focus never leaves the text field, the active
 * option is named by `aria-activedescendant`, and Escape puts focus back where it came from.
 */

const commands: PaletteEntry[] = [
  { id: 'view:needs-triage', label: 'View · Needs triage', hint: 'Failures, last 7 days', keywords: 'view triage', group: 'Views', kind: 'command', run: vi.fn() },
  { id: 'tab:audit', label: 'Go to audit', keywords: 'tab audit navigate', group: 'Navigate', kind: 'command', run: vi.fn() },
  { id: 'command:refresh', label: 'Refresh now', keywords: 'reload refresh', group: 'Commands', kind: 'command', run: vi.fn() },
];

const jobs: Job[] = [
  {
    id: '2026/12/11/job-import', topic: 'com/acme/payments/import', topicLabel: 'Payments Import',
    state: 'FAILED', slingState: 'ERROR', progressStep: 0, progressSteps: 0, retryCount: 0,
    numberOfRetries: 3, terminal: true, allowedActions: [], blockedReasons: {}, phases: [],
  },
];

let host: HTMLElement;

beforeEach(() => {
  host = document.createElement('div');
  host.className = 'ajm-shell';
  document.body.appendChild(host);
  commands.forEach((command) => vi.mocked(command.run).mockClear());
});

afterEach(() => {
  host.remove();
});

function renderPalette(over: Partial<Parameters<typeof CommandPalette>[0]> = {}) {
  return render(
    <CommandPalette
      open
      commands={commands}
      jobs={jobs}
      onOpenJob={() => undefined}
      onClose={() => undefined}
      {...over}
    />,
  );
}

const input = () => screen.getByRole('combobox', { name: 'Search commands and jobs' });
const options = () => within(screen.getByRole('listbox')).getAllByRole('option');

/** The palette runs a command on the frame after it closes, so the frame has to be awaited. */
async function nextFrame() {
  await act(async () => {
    await new Promise((resolve) => requestAnimationFrame(resolve));
  });
}

describe('opening and closing', () => {
  it('renders nothing while it is closed and does not steal focus on mount', () => {
    const trigger = document.createElement('button');
    trigger.textContent = 'Search';
    document.body.appendChild(trigger);
    trigger.focus();
    const main = document.createElement('main');
    main.id = 'ajm-main';
    main.tabIndex = -1;
    document.body.appendChild(main);

    renderPalette({ open: false });

    expect(screen.queryByRole('dialog')).toBeNull();
    expect(trigger).toHaveFocus();
    expect(main).not.toHaveFocus();
    trigger.remove();
    main.remove();
  });

  it('portals to <body> even when the console shell is absent', () => {
    // It used to portal into `.ajm-shell`; under AEM's transformed layout panel that turned the
    // fixed overlay into a box inside the panel. The portal target is the body now.
    host.remove();
    renderPalette();
    expect(document.body.querySelector('dialog[aria-label="Command palette"]')).not.toBeNull();
  });

  it('keeps the console token scope on the portal so the theme applies', () => {
    renderPalette();
    const wrapper = document.body.querySelector('.ajm-portal');
    expect(wrapper).not.toBeNull();
    expect(wrapper?.querySelector('dialog[aria-label="Command palette"]')).not.toBeNull();
    expect(document.body.contains(screen.getByRole('combobox'))).toBe(true);
  });

  it('closes on Escape, on ⌘K and on Ctrl-K', () => {
    const onClose = vi.fn();
    renderPalette({ onClose });
    fireEvent.keyDown(input(), { key: 'Escape' });
    fireEvent.keyDown(input(), { key: 'k', metaKey: true });
    fireEvent.keyDown(input(), { key: 'k', ctrlKey: true });
    expect(onClose).toHaveBeenCalledTimes(3);
  });

  it('keeps Tab inside the palette instead of closing or walking into the page behind it', () => {
    const onClose = vi.fn();
    renderPalette({ onClose });
    input().focus();
    fireEvent.keyDown(input(), { key: 'Tab' });
    expect(onClose).not.toHaveBeenCalled();
    expect(input()).toHaveFocus();
    fireEvent.keyDown(input(), { key: 'Tab', shiftKey: true });
    expect(onClose).not.toHaveBeenCalled();
    expect(input()).toHaveFocus();
  });

  it('closes from the backdrop but not from inside the palette', () => {
    const onClose = vi.fn();
    renderPalette({ onClose });
    fireEvent.mouseDown(screen.getByRole('dialog'));
    expect(onClose).not.toHaveBeenCalled();

    fireEvent.mouseDown(document.body.querySelector('.ajm-palette-backdrop')!);
    expect(onClose).toHaveBeenCalledTimes(1);
  });

  it('restores focus to whatever had it when the palette opened', () => {
    const trigger = document.createElement('button');
    trigger.textContent = 'Search';
    document.body.appendChild(trigger);
    trigger.focus();

    const { rerender } = render(<></>);
    rerender(
      <CommandPalette open commands={commands} jobs={jobs} onOpenJob={() => undefined} onClose={() => undefined} />,
    );
    rerender(
      <CommandPalette open={false} commands={commands} jobs={jobs} onOpenJob={() => undefined} onClose={() => undefined} />,
    );
    expect(trigger).toHaveFocus();
    trigger.remove();
  });

  it('focuses the main region when opened from an unfocused page and closed with Escape', () => {
    const main = document.createElement('main');
    main.id = 'ajm-main';
    main.tabIndex = -1;
    document.body.appendChild(main);
    if (document.activeElement instanceof HTMLElement) document.activeElement.blur();
    expect(document.activeElement).toBe(document.body);

    const { rerender } = render(<></>);
    rerender(
      <CommandPalette open commands={commands} jobs={jobs} onOpenJob={() => undefined} onClose={() => undefined} />,
    );
    fireEvent.keyDown(input(), { key: 'Escape' });
    rerender(
      <CommandPalette open={false} commands={commands} jobs={jobs} onOpenJob={() => undefined} onClose={() => undefined} />,
    );
    expect(main).toHaveFocus();
    main.remove();
  });

 it('focuses the main region when returnFocus is no longer connected', () => {
    const trigger = document.createElement('button');
    document.body.appendChild(trigger);
    trigger.focus();
    const main = document.createElement('main');
    main.id = 'ajm-main';
    main.tabIndex = -1;
    document.body.appendChild(main);

    const { rerender } = render(<></>);
    rerender(
      <CommandPalette open commands={commands} jobs={jobs} onOpenJob={() => undefined} onClose={() => undefined} />,
    );
    trigger.remove();
    rerender(
      <CommandPalette open={false} commands={commands} jobs={jobs} onOpenJob={() => undefined} onClose={() => undefined} />,
    );
    expect(main).toHaveFocus();
    main.remove();
  });

 it('focuses the main region after a route-changing command', async () => {
    const main = document.createElement('main');
    main.id = 'ajm-main';
    main.tabIndex = -1;
    document.body.appendChild(main);
    const run = vi.fn();
    const navCommands = [
      { id: 'tab:audit', label: 'Go to audit', group: 'Navigate', kind: 'command' as const, run },
    ];
    const { rerender } = render(
      <CommandPalette open commands={navCommands} jobs={[]} onOpenJob={() => undefined} onClose={() => undefined} />,
    );
    fireEvent.keyDown(input(), { key: 'Enter' });
    rerender(
      <CommandPalette open={false} commands={navCommands} jobs={[]} onOpenJob={() => undefined} onClose={() => undefined} />,
    );
    await nextFrame();
    await nextFrame();
    expect(run).toHaveBeenCalledTimes(1);
    expect(main).toHaveFocus();
    main.remove();
  });

  it('clears the fallback focus timer after the destination has settled', async () => {
    const main = document.createElement('main');
    main.id = 'ajm-main';
    main.tabIndex = -1;
    document.body.appendChild(main);
    const run = vi.fn();
    const navCommands = [
      { id: 'tab:audit', label: 'Go to audit', group: 'Navigate', kind: 'command' as const, run },
    ];
    const { rerender } = render(
      <CommandPalette open commands={navCommands} jobs={[]} onOpenJob={() => undefined} onClose={() => undefined} />,
    );
    fireEvent.keyDown(input(), { key: 'Enter' });
    rerender(
      <CommandPalette open={false} commands={navCommands} jobs={[]} onOpenJob={() => undefined} onClose={() => undefined} />,
    );
    await nextFrame();
    await nextFrame();
    await new Promise((resolve) => setTimeout(resolve, 120));
    expect(run).toHaveBeenCalledTimes(1);
    expect(main).toHaveFocus();
    main.remove();
  });

  it('cancels a pending route-change focus when another command runs', async () => {
    const main = document.createElement('main');
    main.id = 'ajm-main';
    main.tabIndex = -1;
    document.body.appendChild(main);
    const run = vi.fn();
    const navCommands = [
      { id: 'tab:audit', label: 'Go to audit', group: 'Navigate', kind: 'command' as const, run },
    ];
    render(
      <CommandPalette open commands={navCommands} jobs={[]} onOpenJob={() => undefined} onClose={() => undefined} />,
    );
    fireEvent.keyDown(input(), { key: 'Enter' });
    fireEvent.keyDown(input(), { key: 'Enter' });
    await nextFrame();
    await nextFrame();
    expect(run).toHaveBeenCalledTimes(1);
    main.remove();
  });

  it('focuses the text field on open', async () => {
    renderPalette();
    await nextFrame();
    expect(input()).toHaveFocus();
  });
});

describe('the combobox contract', () => {
  it('points aria-activedescendant at the active option as the arrows move', () => {
    renderPalette();
    // The first option is active as soon as it opens.
    expect(input()).toHaveAttribute('aria-activedescendant', 'ajm-palette-option-0');
    expect(options()[0]).toHaveAttribute('aria-selected', 'true');

    fireEvent.keyDown(input(), { key: 'ArrowDown' });
    expect(input()).toHaveAttribute('aria-activedescendant', 'ajm-palette-option-1');
    expect(options()[1]).toHaveAttribute('aria-selected', 'true');
    expect(options()[0]).toHaveAttribute('aria-selected', 'false');

    fireEvent.keyDown(input(), { key: 'ArrowUp' });
    expect(input()).toHaveAttribute('aria-activedescendant', 'ajm-palette-option-0');
  });

  it('wraps at both ends and jumps with Home and End', () => {
    renderPalette();
    const last = options().length - 1;

    fireEvent.keyDown(input(), { key: 'ArrowUp' });
    expect(input()).toHaveAttribute('aria-activedescendant', `ajm-palette-option-${last}`);

    fireEvent.keyDown(input(), { key: 'End' });
    expect(input()).toHaveAttribute('aria-activedescendant', `ajm-palette-option-${last}`);

    fireEvent.keyDown(input(), { key: 'Home' });
    expect(input()).toHaveAttribute('aria-activedescendant', 'ajm-palette-option-0');
  });

  it('declares itself expanded, controlled by the listbox, with list autocomplete', () => {
    renderPalette();
    expect(input()).toHaveAttribute('aria-expanded', 'true');
    expect(input()).toHaveAttribute('aria-controls', 'ajm-palette-listbox');
    expect(input()).toHaveAttribute('aria-autocomplete', 'list');
  });

  it('resets the active option to the top when the query changes', () => {
    renderPalette();
    fireEvent.keyDown(input(), { key: 'ArrowDown' });
    fireEvent.change(input(), { target: { value: 'ref' } });
    expect(input()).toHaveAttribute('aria-activedescendant', 'ajm-palette-option-0');
  });
});

describe('running a command', () => {
  it('closes first, then runs the active entry', async () => {
    const onClose = vi.fn();
    renderPalette({ onClose });
    fireEvent.keyDown(input(), { key: 'Enter' });
    expect(onClose).toHaveBeenCalledTimes(1);
    expect(commands[0].run).not.toHaveBeenCalled();

    await nextFrame();
    expect(commands[0].run).toHaveBeenCalledTimes(1);
  });

  it('runs the entry the arrows moved to', async () => {
    renderPalette();
    fireEvent.keyDown(input(), { key: 'ArrowDown' });
    fireEvent.keyDown(input(), { key: 'Enter' });
    await nextFrame();
    expect(commands[1].run).toHaveBeenCalledTimes(1);
    expect(commands[0].run).not.toHaveBeenCalled();
  });

  it('runs an entry that is clicked, and tracks the pointer with the active option', async () => {
    renderPalette();
    const third = options()[2];
    fireEvent.mouseEnter(third);
    expect(third).toHaveAttribute('aria-selected', 'true');

    fireEvent.mouseDown(third);
    await nextFrame();
    expect(commands[2].run).toHaveBeenCalledTimes(1);
  });

  it('opens a loaded job from the list', async () => {
    const onOpenJob = vi.fn();
    renderPalette({ onOpenJob });
    const jobOption = options().find((option) => option.textContent?.includes('Payments Import'))!;
    fireEvent.mouseDown(jobOption);
    await nextFrame();
    expect(onOpenJob).toHaveBeenCalledWith(expect.objectContaining({ id: '2026/12/11/job-import' }));
  });
});

describe('searching', () => {
  it('ranks with the query and says how many results are shown', () => {
    renderPalette();
    expect(screen.getByText(`${options().length} shown`)).toBeInTheDocument();

    fireEvent.change(input(), { target: { value: 'refresh' } });
    expect(options()).toHaveLength(1);
    expect(options()[0]).toHaveTextContent('Refresh now');
  });

  it('finds a job by its topic', () => {
    renderPalette();
    fireEvent.change(input(), { target: { value: 'payments' } });
    expect(options()).toHaveLength(1);
    expect(options()[0]).toHaveTextContent('Payments Import');
  });

  it('says so when nothing matches, and names the query', () => {
    renderPalette();
    fireEvent.change(input(), { target: { value: 'zzz' } });
    expect(within(screen.getByRole('listbox')).queryAllByRole('option')).toHaveLength(0);
    expect(screen.getByText(/No command or job matches/)).toHaveTextContent('zzz');
  });

  it('searches the whole job set, not only the loaded rows', async () => {
    const remote: Job = {
      id: '2026/12/12/job-nightly', topic: 'com/acme/reports/nightly', topicLabel: 'Nightly Reports',
      state: 'FAILED', slingState: 'ERROR', progressStep: 0, progressSteps: 0, retryCount: 0,
      numberOfRetries: 3, terminal: true, allowedActions: [], blockedReasons: {}, phases: [],
    };
    const onSearchJobs = vi.fn().mockResolvedValue([remote]);
    renderPalette({ onSearchJobs });

    fireEvent.change(input(), { target: { value: '  nightly  ' } });

    await waitFor(() =>
      expect(onSearchJobs).toHaveBeenCalledWith('nightly', expect.any(AbortSignal)),
    );
    await waitFor(() =>
      expect(options().some((option) => option.textContent?.includes('Nightly Reports'))).toBe(true),
    );
  });

  it('says the search failed instead of pretending the job set is empty', async () => {
    const onSearchJobs = vi.fn().mockRejectedValue(new Error('the list endpoint is down'));
    renderPalette({ onSearchJobs });

    fireEvent.change(input(), { target: { value: 'no-such-job' } });

    await waitFor(() =>
      expect(screen.getByText(/The search failed/)).toHaveTextContent('no-such-job'),
    );
  });

  it('shows a job once when the server returns a row the list already loaded', async () => {
    const onSearchJobs = vi.fn().mockResolvedValue(jobs);
    renderPalette({ onSearchJobs });

    fireEvent.change(input(), { target: { value: 'payments' } });

    await waitFor(() => expect(onSearchJobs).toHaveBeenCalled());
    await waitFor(() => expect(screen.getByText('1 shown')).toBeInTheDocument());
    const matching = options().filter((option) => option.textContent?.includes('Payments Import'));
    expect(matching).toHaveLength(1);
  });

  it('ignores an answer that arrived after a newer query was typed', async () => {
    let resolveFirst: (value: Job[]) => void = () => undefined;
    const first = new Promise<Job[]>((resolve) => {
      resolveFirst = resolve;
    });
    const second: Job = {
      id: '2026/12/12/job-newer', topic: 'com/acme/catalog/sync', topicLabel: 'Catalog Sync',
      state: 'FAILED', slingState: 'ERROR', progressStep: 0, progressSteps: 0, retryCount: 0,
      numberOfRetries: 3, terminal: true, allowedActions: [], blockedReasons: {}, phases: [],
    };
    const onSearchJobs = vi
      .fn()
      .mockImplementationOnce((_query: string, signal: AbortSignal) => {
        signal.addEventListener('abort', () => undefined, { once: true });
        return first;
      })
      .mockResolvedValueOnce([second]);
    renderPalette({ onSearchJobs });

    fireEvent.change(input(), { target: { value: 'stale' } });
    await waitFor(() => expect(onSearchJobs).toHaveBeenCalledTimes(1));
    fireEvent.change(input(), { target: { value: 'catalog' } });
    await waitFor(() => expect(onSearchJobs).toHaveBeenCalledTimes(2));

    await act(async () => {
      resolveFirst(jobs);
      await Promise.resolve();
    });

    await waitFor(() =>
      expect(options().some((option) => option.textContent?.includes('Catalog Sync'))).toBe(true),
    );
    expect(options().some((option) => option.textContent?.includes('Payments Import'))).toBe(false);
  });

  it('does nothing when Enter is pressed with no result', async () => {
    const onClose = vi.fn();
    renderPalette({ onClose });
    fireEvent.change(input(), { target: { value: 'zzz' } });

    fireEvent.keyDown(input(), { key: 'Enter' });

    expect(onClose).not.toHaveBeenCalled();
  });
});
