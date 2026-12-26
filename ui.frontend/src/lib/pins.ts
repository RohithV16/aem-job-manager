
/**
 * Pinned jobs (#10): this browser's watch list, per instance. Pins are deliberately local —
 * the team handoff mechanism is shared views, and a server-side pin store would need its own
 * permission/retention story. The stored `state` is a snapshot: it lets the rail render
 * instantly and lets a state change (running → failed) be noticed and announced once.
 */
export interface PinEntry {
  id: string;
  topicLabel: string;
  state: string;
}

/** Bounded so pinned-job polls stay well under the server's per-user scan rate limit. */
export const MAX_PINS = 20;

export function pinsStorageKey(instanceId: string | undefined): string {
  return `ajm.${instanceId?.trim() || 'unknown'}.pins`;
}

export function readPins(instanceId: string | undefined): PinEntry[] {
  try {
    const raw = window.localStorage.getItem(pinsStorageKey(instanceId));
    if (!raw) return [];
    const parsed = JSON.parse(raw) as unknown;
    if (!Array.isArray(parsed)) return [];
    const seen = new Set<string>();
    const pins: PinEntry[] = [];
    for (const item of parsed) {
      if (!item || typeof item !== 'object') continue;
      const candidate = item as Partial<PinEntry>;
      if (typeof candidate.id !== 'string' || !candidate.id || seen.has(candidate.id)) continue;
      seen.add(candidate.id);
      pins.push({
        id: candidate.id,
        topicLabel: typeof candidate.topicLabel === 'string' ? candidate.topicLabel : candidate.id,
        state: typeof candidate.state === 'string' ? candidate.state : '',
      });
      if (pins.length >= MAX_PINS) break;
    }
    return pins;
  } catch {
    return [];
  }
}

export function writePins(instanceId: string | undefined, pins: readonly PinEntry[]): void {
  try {
    window.localStorage.setItem(pinsStorageKey(instanceId), JSON.stringify(pins.slice(0, MAX_PINS)));
  } catch {
    // A preference that cannot be persisted is not worth breaking the console over.
  }
}

export function isPinned(pins: readonly PinEntry[], jobId: string): boolean {
  return pins.some((pin) => pin.id === jobId);
}

/** Toggle one pin. Adding past the cap returns the list unchanged — the caller explains why. */
export function togglePin(pins: readonly PinEntry[], entry: PinEntry): PinEntry[] {
  if (isPinned(pins, entry.id)) {
    return pins.filter((pin) => pin.id !== entry.id);
  }
  if (pins.length >= MAX_PINS) return [...pins];
  return [...pins, entry];
}

export function removePin(pins: readonly PinEntry[], jobId: string): PinEntry[] {
  return pins.filter((pin) => pin.id !== jobId);
}
