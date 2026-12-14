import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { ViewBar } from '../components/ViewBar';
import { MOTION_MS } from '../lib/motion';
import {
  allViews,
  applyViewFilters,
  parseSharedFilters,
  sharedViewDefs,
  type SavedView,
} from '../lib/views';
import { defaultFilters } from '../lib/urlState';
import type { SharedView } from '../api/types';

/**
 * Gap #2: one bar, three kinds of view.
 *
 * These are the guarantees the merge has to hold: the team's views appear beside the built-ins and
 * this browser's, each button says where it lives (so "where did my view go" has an answer), and
 * removing one takes the right path — the shared store for a team view, `localStorage` for a
 * personal one. A save that the server refuses keeps the form open with the reason, because a form
 * that closes on a failed save is a lie about what the team can see.
 */

const shared: SharedView[] = [
  {
    id: 'commerce-failures',
    name: 'Commerce failures',
    filters: JSON.stringify({ ...defaultFilters, scope: 'vendor:acme', states: ['FAILED'], range: '6h' }),
    createdBy: 'alice',
    savedAt: 1_765_670_400_000,
  },
];

const personal: SavedView = {
  id: 'my-desk',
  name: 'My desk',
  filters: { ...defaultFilters, q: 'import' },
  savedAt: 2,
};

function bar(over: Partial<Parameters<typeof ViewBar>[0]> = {}) {
  return (
    <ViewBar
      views={allViews([personal], sharedViewDefs(shared))}
      activeId={null}
      canSave
      currentUserId="alice"
      isAdmin={false}
      onApply={() => undefined}
      onSave={() => undefined}
      onDelete={() => undefined}
      {...over}
    />
  );
}

describe('the view bar merges built-in, shared and personal views', () => {
  it('offers all three kinds, and says where each saved view lives', () => {
    render(bar());

    // Built-ins are always there.
    expect(screen.getByRole('button', { name: 'Needs triage' })).toBeInTheDocument();
    // The team's view, from the instance store.
    const team = screen.getByRole('button', { name: 'Commerce failures' });
    expect(team).toHaveAttribute('data-view-kind', 'shared');
    expect(team).toHaveAttribute('title', 'Shared view · saved by alice');
    // This browser's own, labelled so nobody goes looking for it on another machine.
    const mine = screen.getByRole('button', { name: 'My desk' });
    expect(mine).toHaveAttribute('data-view-kind', 'personal');
    expect(screen.getByText('this browser')).toBeInTheDocument();
    expect(screen.getByText('shared')).toBeInTheDocument();
  });

  it('applies the filters a shared view was saved with, not just its name', () => {
    const onApply = vi.fn();
    render(bar({ onApply }));

    fireEvent.click(screen.getByRole('button', { name: 'Commerce failures' }));

    const applied = onApply.mock.calls[0][0];
    expect(applied.id).toBe('commerce-failures');
    // A saved view restores every dimension it stored.
    const filters = applyViewFilters(applied, defaultFilters);
    expect(filters.scope).toBe('vendor:acme');
    expect(filters.states).toEqual(['FAILED']);
    expect(filters.range).toBe('6h');
  });

  it('names the active view as current, including a shared one', () => {
    render(bar({ activeId: 'commerce-failures' }));

    expect(screen.getByRole('button', { name: 'Commerce failures' }))
      .toHaveAttribute('aria-current', 'page');
    expect(screen.getByRole('button', { name: 'Needs triage' })).not.toHaveAttribute('aria-current');
  });

  it('deletes by id so the shell can pick the store the view lives in', () => {
    const onDelete = vi.fn();
    render(bar({ onDelete }));

    fireEvent.click(screen.getByRole('button', { name: 'Delete view Commerce failures' }));
    expect(onDelete).toHaveBeenCalledWith('commerce-failures');

    fireEvent.click(screen.getByRole('button', { name: 'Delete view My desk' }));
    expect(onDelete).toHaveBeenLastCalledWith('my-desk');
    // Built-ins are not removable.
    expect(screen.queryByRole('button', { name: 'Delete view Needs triage' })).toBeNull();
  });

  it('shows a shared view even when this browser has never saved anything', () => {
    render(bar({ views: allViews([], sharedViewDefs(shared)) }));

    expect(screen.getByRole('button', { name: 'Commerce failures' })).toBeInTheDocument();
  });
});

describe('a shared payload the console cannot read', () => {
  it('falls back to the pristine filters instead of emptying the bar', () => {
    expect(parseSharedFilters('{not json')).toEqual(defaultFilters);
    expect(parseSharedFilters(null)).toEqual(defaultFilters);
    // A value the URL cannot express is dropped rather than kept as a dead field.
    expect(parseSharedFilters('{"range":"decade","q":"kept"}').range).toBe(defaultFilters.range);
    expect(parseSharedFilters('{"range":"decade","q":"kept"}').q).toBe('kept');
  });

  it('drops a record whose id the route could not carry', () => {
    const defs = sharedViewDefs([
      { id: 'Not An Id', name: 'Bad', filters: '{}' },
      { id: 'fine-id', name: 'Fine', filters: '{}' },
    ]);

    expect(defs.map((def) => def.id)).toEqual(['fine-id']);
  });

  it('does not show the same view twice when a personal copy shares the name', () => {
    const shadowed: SavedView = {
      id: 'commerce-failures', name: 'Commerce failures', filters: defaultFilters, savedAt: 1,
    };

    const views = allViews([shadowed], sharedViewDefs(shared));

    expect(views.filter((view) => view.name === 'Commerce failures')).toHaveLength(1);
    expect(views.find((view) => view.name === 'Commerce failures')?.kind).toBe('shared');
  });
});

describe('who may delete a view, and only once', () => {
  it('offers no delete control to a caller who may not save at all', () => {
    render(bar({ canSave: false }));

    // A viewer cannot save a view, so removing one is not an offer the bar can make.
    expect(screen.queryByRole('button', { name: /^Delete view / })).toBeNull();
    expect(screen.getByRole('button', { name: /Save view/ })).toBeDisabled();
  });

  it('hides another operator’s shared view from a non-administrator, and keeps their own', () => {
    render(bar({ currentUserId: 'bob', isAdmin: false }));

    // 'Commerce failures' was saved by alice: only she or an administrator may remove it.
    expect(screen.queryByRole('button', { name: 'Delete view Commerce failures' })).toBeNull();
    // A personal view lives in this browser, so it is bob's own by construction.
    expect(screen.getByRole('button', { name: 'Delete view My desk' })).toBeInTheDocument();
  });

  it('lets an administrator remove any shared view', () => {
    render(bar({ currentUserId: 'bob', isAdmin: true }));

    expect(screen.getByRole('button', { name: 'Delete view Commerce failures' })).toBeInTheDocument();
  });

  it('deletes once while the request is in flight', () => {
    const onDelete = vi.fn(() => new Promise<void>(() => undefined));
    render(bar({ onDelete }));

    const remove = screen.getByRole('button', { name: 'Delete view Commerce failures' });
    fireEvent.click(remove);
    fireEvent.click(remove);

    expect(onDelete).toHaveBeenCalledTimes(1);
    // The control says it is working, so the second click is refused by the UI as well as the guard.
    expect(screen.getByRole('button', { name: /Deleting view Commerce failures/ })).toBeDisabled();
  });

  it('saves once while the request is in flight', () => {
    const onSave = vi.fn(() => new Promise<string | undefined>(() => undefined));
    render(bar({ onSave }));

    fireEvent.click(screen.getByRole('button', { name: /Save view/ }));
    fireEvent.change(screen.getByLabelText('View name'), { target: { value: 'Commerce failures' } });
    const save = screen.getByRole('button', { name: 'Save' });
    fireEvent.click(save);
    fireEvent.click(save);

    expect(onSave).toHaveBeenCalledTimes(1);
  });
});

describe('saving a team view', () => {
  it('keeps the form open with the server’s refusal instead of closing on a failed save', async () => {
    let settle: (problem: string | undefined) => void = () => undefined;
    const onSave = vi.fn(() => new Promise<string | undefined>((resolve) => {
      settle = resolve;
    }));
    render(bar({ onSave }));

    fireEvent.click(screen.getByRole('button', { name: /Save view/ }));
    fireEvent.change(screen.getByLabelText('View name'), { target: { value: 'Commerce failures' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));

    // In flight: the button says so and the form stays.
    expect(screen.getByRole('button', { name: /Saving/ })).toBeInTheDocument();
    expect(screen.getByLabelText('View name')).toHaveValue('Commerce failures');

    settle('The shared view could not be saved.');

    expect(await screen.findByRole('alert')).toHaveTextContent('The shared view could not be saved.');
    expect(screen.getByLabelText('View name')).toHaveValue('Commerce failures');
  });

  it('closes the form once the server accepted the view', async () => {
    const onSave = vi.fn(() => Promise.resolve(undefined));
    render(bar({ onSave }));

    fireEvent.click(screen.getByRole('button', { name: /Save view/ }));
    fireEvent.change(screen.getByLabelText('View name'), { target: { value: 'Commerce failures' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));

    await waitFor(() => expect(screen.queryByLabelText('View name')).toBeNull());
    expect(onSave).toHaveBeenCalledWith('Commerce failures');
  });

  it('shows a synchronous refusal without opening a round trip', () => {
    const onSave = vi.fn(() => 'Give the view a name.');
    render(bar({ onSave }));

    fireEvent.click(screen.getByRole('button', { name: /Save view/ }));
    fireEvent.change(screen.getByLabelText('View name'), { target: { value: 'x' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));

    expect(screen.getByRole('alert')).toHaveTextContent('Give the view a name.');
  });
});

describe('a view that has just been saved announces itself', () => {
  const vendorX: SavedView = {
    id: 'vendor-x',
    name: 'Vendor X',
    filters: { ...defaultFilters, vendor: 'x' },
    savedAt: 3,
  };

  it('tints the new view, once, and nothing else in the bar', () => {
    const { rerender } = render(bar());
    // The bar's own contents are not news.
    expect(document.querySelectorAll('[data-fresh]')).toHaveLength(0);

    rerender(bar({ views: allViews([personal, vendorX], sharedViewDefs(shared)) }));

    const fresh = [...document.querySelectorAll('[data-fresh="true"]')];
    expect(fresh).toHaveLength(1);
    expect(fresh[0]).toHaveTextContent('Vendor X');
    // The pill it wraps is still the same control; the marker decorates it, it does not replace it.
    expect(fresh[0].querySelector('.ajm-views__button')).toHaveTextContent('Vendor X');
  });

  it('clears the marker rather than leaving a permanent "new" state', () => {
    vi.useFakeTimers();
    const { rerender } = render(bar());
    rerender(bar({ views: allViews([personal, vendorX], sharedViewDefs(shared)) }));
    expect(document.querySelectorAll('[data-fresh="true"]')).toHaveLength(1);

    act(() => { vi.advanceTimersByTime(MOTION_MS.flash); });
    expect(document.querySelectorAll('[data-fresh]')).toHaveLength(0);
    vi.useRealTimers();
  });

  it('restarts the tint when a second view is saved while the first is still fresh', () => {
    vi.useFakeTimers();
    const { rerender } = render(bar());
    rerender(bar({ views: allViews([personal, vendorX], sharedViewDefs(shared)) }));
    act(() => { vi.advanceTimersByTime(MOTION_MS.flash / 2); });

    const vendorY: SavedView = { ...vendorX, id: 'vendor-y', name: 'Vendor Y' };
    rerender(bar({ views: allViews([personal, vendorX, vendorY], sharedViewDefs(shared)) }));
    // The second arrival takes over the tint rather than leaving the first one to clear it early.
    const fresh = [...document.querySelectorAll('[data-fresh="true"]')];
    expect(fresh).toHaveLength(1);
    expect(fresh[0]).toHaveTextContent('Vendor Y');

    act(() => { vi.advanceTimersByTime(MOTION_MS.flash); });
    expect(document.querySelectorAll('[data-fresh]')).toHaveLength(0);
    vi.useRealTimers();
  });

  it('does not mark a rename or an overwrite — the same view did not arrive', () => {
    const { rerender } = render(bar());
    rerender(bar({ views: allViews([{ ...personal, name: 'My desk (renamed)' }], sharedViewDefs(shared)) }));
    expect(document.querySelectorAll('[data-fresh]')).toHaveLength(0);
  });

  it('does not mark a new built-in preset', () => {
    const { rerender } = render(bar());
    const extraPreset = {
      id: 'preset-x', name: 'Preset X', description: 'A preset', builtin: true, filters: defaultFilters,
    };
    rerender(bar({ views: [...allViews([personal], sharedViewDefs(shared)), extraPreset] }));
    expect(document.querySelectorAll('[data-fresh]')).toHaveLength(0);
  });

  it('still marks the new view when the OS asks for less motion — as a tint, not a movement', () => {
    vi.stubGlobal('matchMedia', (query: string) => ({
      matches: query.includes('prefers-reduced-motion: reduce'),
      media: query,
      addEventListener: () => undefined,
      removeEventListener: () => undefined,
    }));
    const { rerender } = render(bar());
    rerender(bar({ views: allViews([personal, vendorX], sharedViewDefs(shared)) }));
    expect(document.querySelectorAll('[data-fresh="true"]')).toHaveLength(1);
    vi.unstubAllGlobals();
  });
});
