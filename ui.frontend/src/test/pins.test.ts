import { beforeEach, describe, expect, it, vi } from 'vitest';
import {
  MAX_PINS, isPinned, pinsStorageKey, readPins, removePin, togglePin, writePins,
} from '../lib/pins';

describe('pinned jobs storage (#10)', () => {
  beforeEach(() => {
    window.localStorage.clear();
  });

  it('keys pins per instance', () => {
    expect(pinsStorageKey('instance-a')).toBe('ajm.instance-a.pins');
    expect(pinsStorageKey(undefined)).toBe('ajm.unknown.pins');
  });

  it('round-trips pins and tolerates corrupt or partial data', () => {
    writePins('inst', [
      { id: 'job-1', topicLabel: 'Import', state: 'ACTIVE' },
      { id: 'job-2', topicLabel: 'Export', state: 'FAILED' },
    ]);
    expect(readPins('inst')).toEqual([
      { id: 'job-1', topicLabel: 'Import', state: 'ACTIVE' },
      { id: 'job-2', topicLabel: 'Export', state: 'FAILED' },
    ]);

    window.localStorage.setItem('ajm.inst.pins', '{not json');
    expect(readPins('inst')).toEqual([]);

    window.localStorage.setItem('ajm.inst.pins', JSON.stringify({ not: 'an array' }));
    expect(readPins('inst')).toEqual([]);

    window.localStorage.setItem('ajm.inst.pins', JSON.stringify([
      null, 7,
      { id: 'job-1', topicLabel: 'Import', state: 'ACTIVE' },
      { id: 'job-1', topicLabel: 'Dup', state: 'FAILED' },
      { id: 'job-2' },
    ]));
    expect(readPins('inst')).toEqual([
      { id: 'job-1', topicLabel: 'Import', state: 'ACTIVE' },
      { id: 'job-2', topicLabel: 'job-2', state: '' },
    ]);
  });

  it('caps read pins at MAX_PINS', () => {
    window.localStorage.setItem('ajm.inst.pins', JSON.stringify(
      Array.from({ length: MAX_PINS + 5 }, (_, index) => ({
        id: `job-${index}`, topicLabel: `Job ${index}`, state: 'ACTIVE',
      })),
    ));
    expect(readPins('inst')).toHaveLength(MAX_PINS);
  });

  it('never throws when storage is unavailable', () => {
    const spy = vi.spyOn(Storage.prototype, 'getItem').mockImplementation(() => {
      throw new Error('denied');
    });
    expect(readPins('inst')).toEqual([]);
    spy.mockRestore();
    const setSpy = vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => {
      throw new Error('denied');
    });
    expect(() => writePins('inst', [])).not.toThrow();
    setSpy.mockRestore();
  });

  it('toggles, dedupes and enforces the pin cap', () => {
    const pins = [{ id: 'job-1', topicLabel: 'One', state: 'ACTIVE' }];
    expect(isPinned(pins, 'job-1')).toBe(true);
    expect(isPinned(pins, 'job-2')).toBe(false);

    const added = togglePin(pins, { id: 'job-2', topicLabel: 'Two', state: 'QUEUED' });
    expect(added.map((pin) => pin.id)).toEqual(['job-1', 'job-2']);

    const removed = togglePin(added, { id: 'job-1', topicLabel: 'One', state: 'ACTIVE' });
    expect(removed.map((pin) => pin.id)).toEqual(['job-2']);

    expect(removePin(added, 'job-2').map((pin) => pin.id)).toEqual(['job-1']);
    expect(removePin(added, 'missing')).toHaveLength(2);

    const full = Array.from({ length: MAX_PINS }, (_, index) => ({
      id: `job-${index}`, topicLabel: `Job ${index}`, state: 'ACTIVE',
    }));
    // Adding past the cap returns the list unchanged — the caller surfaces the limit.
    expect(togglePin(full, { id: 'overflow', topicLabel: 'Overflow', state: 'ACTIVE' })).toEqual(full);
  });
});
