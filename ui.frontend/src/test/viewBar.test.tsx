import { act, fireEvent, render, screen, waitFor } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { ViewBar } from '../components/ViewBar';
import { MOTION_MS } from '../lib/motion';
import {
  allViews,
  applyViewFilters,
  parseSharedFilters,
  sharedViewDefs,
} from '../lib/views';
import { defaultFilters } from '../lib/urlState';
import type { SharedView } from '../api/types';

/**
 * Gap #2: one bar, two kinds of view — the built-in presets and the team's shared views.
 *
 * These are the guarantees the merge has to hold: the team's views appear beside the built-ins,
 * each button says where it lives, and removing one takes the shared store path. A save that the
 * server refuses keeps the form open with the reason, because a form that closes on a failed save
 * is a lie about what the team can see.
 */

const shared: SharedView[] = [
  {
    id: 'commerce-failures',
    name: 'Commerce failures',
    filters: JSON.stringify({ ...defaultFilters, scope: 'ootb', states: ['FAILED'], range: '6h' }),
    createdBy: 'alice',
    savedAt: 1_765_670_400_000,
  },
];

function teamView(id: string, name: string) {
  return sharedViewDefs([{
    id, name, filters: JSON.stringify(defaultFilters), createdBy: 'alice', savedAt: 3,
  }])[0];
}

function bar(over: Partial<Parameters<typeof ViewBar>[0]> = {}) {
  return (
    <ViewBar
      views={allViews(sharedViewDefs(shared))}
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

describe('the view bar merges built-in and shared views', () => {
  it('offers both kinds, and says where each saved view lives', () => {
    render(bar());

    // Built-ins are always there.
    expect(screen.getByRole('button', { name: 'Needs triage' })).toBeInTheDocument();
    // The team's view, from the instance store.
    const team = screen.getByRole('button', { name: 'Commerce failures' });
    expect(team).toHaveAttribute('data-view-kind', 'shared');
    expect(team).toHaveAttribute('title', 'Shared view · saved by alice');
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
    expect(filters.scope).toBe('ootb');
    expect(filters.states).toEqual(['FAILED']);
    expect(filters.range).toBe('6h');
  });

  it('names the active view as current, including a shared one', () => {
    render(bar({ activeId: 'commerce-failures' }));

    expect(screen.getByRole('button', { name: 'Commerce failures' }))
      .toHaveAttribute('aria-current', 'page');
    expect(screen.getByRole('button', { name: 'Needs triage' })).not.toHaveAttribute('aria-current');
  });

  it('deletes by id only after the operator confirms', async () => {
    const onDelete = vi.fn();
    render(bar({ onDelete }));

    fireEvent.click(screen.getByRole('button', { name: 'Delete view Commerce failures' }));
    expect(onDelete).not.toHaveBeenCalled();
    expect(screen.getByRole('heading', { name: /Delete shared view/ })).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'Delete view' }));
    expect(onDelete).toHaveBeenCalledWith('commerce-failures');
    // The row's trigger is gone with the view, so focus lands on the next view control.
    await waitFor(() => expect(document.activeElement).toHaveClass('ajm-views__button'));

    // Built-ins are not removable.
    expect(screen.queryByRole('button', { name: 'Delete view Needs triage' })).toBeNull();
  });

  it('keeps the view when the confirmation is cancelled', () => {
    const onDelete = vi.fn();
    render(bar({ onDelete }));

    fireEvent.click(screen.getByRole('button', { name: 'Delete view Commerce failures' }));
    fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));

    expect(onDelete).not.toHaveBeenCalled();
    expect(screen.queryByRole('heading', { name: /Delete shared view/ })).toBeNull();
    expect(screen.getByRole('button', { name: 'Delete view Commerce failures' })).toBeInTheDocument();
  });

  it('shows a shared view even when the store has only that view', () => {
    render(bar({ views: allViews(sharedViewDefs(shared)) }));

    expect(screen.getByRole('button', { name: 'Commerce failures' })).toBeInTheDocument();
  });
});

describe('a shared payload the console cannot read', () => {
  it('falls back to the pristine filters instead of emptying the bar', () => {
    expect(parseSharedFilters('{not json')).toEqual(defaultFilters);
    expect(parseSharedFilters(null)).toEqual(defaultFilters);
    // A value the server cannot express is dropped rather than kept as a dead field.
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
});

describe('who may delete a view, and only once', () => {
  it('offers no delete control to a caller who may not save at all', () => {
    render(bar({ canSave: false }));

    // A viewer cannot save a view, so removing one is not an offer the bar can make.
    expect(screen.queryByRole('button', { name: /^Delete view / })).toBeNull();
    expect(screen.getByRole('button', { name: /Save view/ })).toBeDisabled();
  });

  it('hides another operator’s shared view from a non-administrator', () => {
    render(bar({ currentUserId: 'bob', isAdmin: false }));

    // 'Commerce failures' was saved by alice: only she or an administrator may remove it.
    expect(screen.queryByRole('button', { name: 'Delete view Commerce failures' })).toBeNull();
  });

  it('lets an administrator remove any shared view', () => {
    render(bar({ currentUserId: 'bob', isAdmin: true }));

    expect(screen.getByRole('button', { name: 'Delete view Commerce failures' })).toBeInTheDocument();
  });

  it('deletes once while the request is in flight', () => {
    const onDelete = vi.fn(() => new Promise<void>(() => undefined));
    render(bar({ onDelete }));

    fireEvent.click(screen.getByRole('button', { name: 'Delete view Commerce failures' }));
    fireEvent.click(screen.getByRole('button', { name: 'Delete view' }));
    // A second confirm is refused while the request is pending.
    expect(screen.getByRole('button', { name: 'Working…' })).toBeDisabled();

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

  it('shows the fallback message when saving rejects without an Error', async () => {
    const onSave = vi.fn(() => Promise.reject('nope'));
    render(bar({ onSave }));

    fireEvent.click(screen.getByRole('button', { name: /Save view/ }));
    fireEvent.change(screen.getByLabelText('View name'), { target: { value: 'Commerce failures' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));

    expect(await screen.findByRole('alert')).toHaveTextContent('The view could not be saved.');
  });
});

describe('editing a shared view', () => {
  it('renames synchronously, closes the form and passes the replace-filters choice', () => {
    const onEdit = vi.fn(() => undefined);
    render(bar({ onEdit }));

    fireEvent.click(screen.getByRole('button', { name: 'Edit view Commerce failures' }));
    const input = screen.getByLabelText('Edit view name');
    expect(input).toHaveValue('Commerce failures');
    expect(input).toHaveFocus();
    fireEvent.change(input, { target: { value: 'Commerce incidents' } });
    fireEvent.click(screen.getByRole('checkbox', { name: /Replace filters with the current filters/ }));
    fireEvent.click(screen.getByRole('button', { name: 'Save changes' }));

    expect(onEdit).toHaveBeenCalledWith('commerce-failures', 'Commerce incidents', true);
    expect(screen.queryByLabelText('Edit view name')).toBeNull();
  });

  it('shows a synchronous edit refusal without closing or calling the server', () => {
    const onEdit = vi.fn(() => 'Another view is already named "Commerce incidents".');
    render(bar({ onEdit }));

    fireEvent.click(screen.getByRole('button', { name: 'Edit view Commerce failures' }));
    fireEvent.click(screen.getByRole('button', { name: 'Save changes' }));

    expect(onEdit).toHaveBeenCalledWith('commerce-failures', 'Commerce failures', false);
    expect(screen.getByRole('alert')).toHaveTextContent('Another view is already named "Commerce incidents".');
    expect(screen.getByLabelText('Edit view name')).toBeInTheDocument();
  });

  it('keeps the edit form open while the server round trip is pending and shows its refusal', async () => {
    let settle: (problem: string | undefined) => void = () => undefined;
    const onEdit = vi.fn(() => new Promise<string | undefined>((resolve) => {
      settle = resolve;
    }));
    render(bar({ onEdit }));

    fireEvent.click(screen.getByRole('button', { name: 'Edit view Commerce failures' }));
    const input = screen.getByLabelText('Edit view name');
    fireEvent.change(input, { target: { value: 'Renamed' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save changes' }));

    expect(onEdit).toHaveBeenCalledTimes(1);
    expect(screen.getByRole('button', { name: /Saving/ })).toBeDisabled();
    expect(screen.getByRole('checkbox')).toBeDisabled();
    // A second submit while the promise is in flight is ignored.
    fireEvent.submit(input.closest('form')!);
    expect(onEdit).toHaveBeenCalledTimes(1);

    settle('The shared view could not be saved.');
    expect(await screen.findByRole('alert')).toHaveTextContent('The shared view could not be saved.');
    expect(screen.getByLabelText('Edit view name')).toHaveValue('Renamed');
  });

  it('closes the edit form once the server accepts the change', async () => {
    const onEdit = vi.fn(() => Promise.resolve(undefined));
    render(bar({ onEdit }));

    fireEvent.click(screen.getByRole('button', { name: 'Edit view Commerce failures' }));
    fireEvent.change(screen.getByLabelText('Edit view name'), { target: { value: 'Renamed' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save changes' }));

    await waitFor(() => expect(screen.queryByLabelText('Edit view name')).toBeNull());
    expect(onEdit).toHaveBeenCalledWith('commerce-failures', 'Renamed', false);
  });

  it('reports an edit rejection', async () => {
    const onEdit = vi.fn(() => Promise.reject('nope'));
    render(bar({ onEdit }));

    fireEvent.click(screen.getByRole('button', { name: 'Edit view Commerce failures' }));
    fireEvent.click(screen.getByRole('button', { name: 'Save changes' }));
    expect(await screen.findByRole('alert')).toHaveTextContent('The view could not be saved.');
  });

  it('closes an edit on Escape and on Cancel, and disables edit when no handler is supplied', () => {
    const onEdit = vi.fn(() => undefined);
    const { rerender } = render(bar({ onEdit }));

    fireEvent.click(screen.getByRole('button', { name: 'Edit view Commerce failures' }));
    fireEvent.keyDown(screen.getByLabelText('Edit view name'), { key: 'Escape' });
    expect(screen.queryByLabelText('Edit view name')).toBeNull();

    fireEvent.click(screen.getByRole('button', { name: 'Edit view Commerce failures' }));
    fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
    expect(screen.queryByLabelText('Edit view name')).toBeNull();
    expect(onEdit).not.toHaveBeenCalled();

    rerender(bar({ onEdit: undefined }));
    expect(screen.getByRole('button', { name: 'Edit view Commerce failures' })).toBeDisabled();
  });

  it('shows the creator or shared-with-team note and disabled controls in the Admin panel when writes are off', () => {
    const views = allViews(sharedViewDefs([
      ...shared,
      { id: 'anon', name: 'Anonymous team view', filters: JSON.stringify(defaultFilters), savedAt: 5 } as SharedView,
    ]));
    render(bar({
      views,
      variant: 'panel',
      isAdmin: true,
      canSave: false,
      currentUserId: 'bob',
      onEdit: vi.fn(),
      onDelete: vi.fn(),
    }));

    expect(screen.getByText('saved by alice')).toBeInTheDocument();
    expect(screen.getByText('shared with the team')).toBeInTheDocument();
    const edit = screen.getByRole('button', { name: 'Edit view Commerce failures' });
    expect(edit).toBeDisabled();
    expect(edit).toHaveAttribute('title', 'Enable writes to edit this view');
    expect(screen.getByRole('button', { name: 'Delete view Commerce failures' })).toBeDisabled();
  });
});

describe('the compact view list search', () => {
  const many: SharedView[] = [
    ...shared,
    { id: 'v2', name: 'Vendor B', filters: JSON.stringify(defaultFilters), createdBy: 'bob', savedAt: 2 },
    { id: 'v3', name: 'Vendor C', filters: JSON.stringify(defaultFilters), createdBy: 'carol', savedAt: 3 },
    { id: 'v4', name: 'Payments', filters: JSON.stringify(defaultFilters), createdBy: 'dave', savedAt: 4 },
  ];
  const views = allViews(sharedViewDefs(many));

  it('filters both groups by name, description or creator, clears, and explains no matches', () => {
    render(bar({ views }));

    const search = screen.getByLabelText('Search views');
    fireEvent.change(search, { target: { value: 'bob' } });
    expect(screen.getByRole('button', { name: 'Vendor B' })).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Commerce failures' })).toBeNull();
    expect(screen.queryByRole('button', { name: 'Needs triage' })).toBeNull();

    fireEvent.click(screen.getByRole('button', { name: 'Clear view search' }));
    expect(search).toHaveValue('');
    expect(screen.getByRole('button', { name: 'Needs triage' })).toBeInTheDocument();

    fireEvent.change(search, { target: { value: 'nothing matches' } });
    expect(screen.getByText('No views match “nothing matches”.')).toBeInTheDocument();
    expect(screen.queryByRole('button', { name: 'Needs triage' })).toBeNull();
  });

  it('does not render search for a short list', () => {
    render(bar());
    expect(screen.queryByLabelText('Search views')).toBeNull();
  });

  it('keeps the active search input when the list shrinks below the threshold', () => {
    const { rerender } = render(bar({ views }));
    fireEvent.change(screen.getByLabelText('Search views'), { target: { value: 'bob' } });
    expect(screen.queryByRole('button', { name: 'Needs triage' })).toBeNull();

    const shortViews = allViews(sharedViewDefs(shared.slice(0, 1)));
    rerender(bar({ views: shortViews }));
    const search = screen.getByLabelText('Search views');
    expect(search).toHaveValue('bob');
    expect(screen.queryByRole('button', { name: 'Needs triage' })).toBeNull();
    expect(screen.getByRole('button', { name: 'Clear view search' })).toBeInTheDocument();
  });
});

describe('async shared-view deletion failures', () => {
  it('settles a rejected delete instead of leaving the row stuck in flight', async () => {
    const onDelete = vi.fn(() => Promise.reject(new Error('Only the creator may delete it.')));
    render(bar({ onDelete }));

    fireEvent.click(screen.getByRole('button', { name: 'Delete view Commerce failures' }));
    fireEvent.click(screen.getByRole('button', { name: 'Delete view' }));

    await waitFor(() => expect(screen.getByRole('button', { name: 'Delete view Commerce failures' })).toBeEnabled());
    expect(onDelete).toHaveBeenCalledTimes(1);
    // The refusal stays visible in the still-open confirmation.
    expect(screen.getByRole('dialog')).toBeInTheDocument();
    expect(screen.getByRole('alert')).toHaveTextContent('Only the creator may delete it.');
    fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
    expect(screen.queryByRole('dialog')).toBeNull();
  });
});

describe('a view that has just been saved announces itself', () => {
  const vendorX = teamView('vendor-x', 'Vendor X');

  it('tints the new view, once, and nothing else in the bar', () => {
    const { rerender } = render(bar());
    // The bar's own contents are not news.
    expect(document.querySelectorAll('[data-fresh]')).toHaveLength(0);

    rerender(bar({ views: allViews([...sharedViewDefs(shared), vendorX]) }));

    const fresh = [...document.querySelectorAll('[data-fresh="true"]')];
    expect(fresh).toHaveLength(1);
    expect(fresh[0]).toHaveTextContent('Vendor X');
    // The pill it wraps is still the same control; the marker decorates it, it does not replace it.
    expect(fresh[0].querySelector('.ajm-views__button')).toHaveTextContent('Vendor X');
  });

  it('clears the marker rather than leaving a permanent "new" state', () => {
    vi.useFakeTimers();
    const { rerender } = render(bar());
    rerender(bar({ views: allViews([...sharedViewDefs(shared), vendorX]) }));
    expect(document.querySelectorAll('[data-fresh="true"]')).toHaveLength(1);

    act(() => { vi.advanceTimersByTime(MOTION_MS.flash); });
    expect(document.querySelectorAll('[data-fresh]')).toHaveLength(0);
    vi.useRealTimers();
  });

  it('restarts the tint when a second view is saved while the first is still fresh', () => {
    vi.useFakeTimers();
    const { rerender } = render(bar());
    rerender(bar({ views: allViews([...sharedViewDefs(shared), vendorX]) }));
    act(() => { vi.advanceTimersByTime(MOTION_MS.flash / 2); });

    const vendorY = teamView('vendor-y', 'Vendor Y');
    rerender(bar({ views: allViews([...sharedViewDefs(shared), vendorX, vendorY]) }));
    // The second arrival takes over the tint rather than leaving the first one to clear it early.
    const fresh = [...document.querySelectorAll('[data-fresh="true"]')];
    expect(fresh).toHaveLength(1);
    expect(fresh[0]).toHaveTextContent('Vendor Y');

    act(() => { vi.advanceTimersByTime(MOTION_MS.flash); });
    expect(document.querySelectorAll('[data-fresh]')).toHaveLength(0);
    vi.useRealTimers();
  });

  it('does not mark a rename or an overwrite — the same view did not arrive', () => {
    const { rerender } = render(bar({ views: allViews([...sharedViewDefs(shared), vendorX]) }));
    expect(document.querySelectorAll('[data-fresh]')).toHaveLength(0);
    rerender(bar({ views: allViews([...sharedViewDefs(shared), { ...vendorX, name: 'Vendor X (renamed)' }]) }));
    expect(document.querySelectorAll('[data-fresh]')).toHaveLength(0);
  });

  it('does not mark a new built-in preset', () => {
    const { rerender } = render(bar());
    const extraPreset = {
      id: 'preset-x', name: 'Preset X', description: 'A preset', builtin: true, filters: defaultFilters,
    };
    rerender(bar({ views: [...allViews(sharedViewDefs(shared)), extraPreset] }));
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
    rerender(bar({ views: allViews([...sharedViewDefs(shared), vendorX]) }));
    expect(document.querySelectorAll('[data-fresh="true"]')).toHaveLength(1);
    vi.unstubAllGlobals();
  });
});
