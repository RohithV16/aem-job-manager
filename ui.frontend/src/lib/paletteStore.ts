import { useSyncExternalStore } from 'react';

/**
 * Shell state for the command palette. Kept outside `App` so opening or closing the palette
 * re-renders only the palette, not the jobs page and the chrome.
 */
let paletteOpen = false;
const listeners = new Set<() => void>();

function emit(): void {
  listeners.forEach((listener) => listener());
}

export function setPaletteOpen(next: boolean): void {
  if (paletteOpen === next) return;
  paletteOpen = next;
  emit();
}

export function openPalette(): void {
  setPaletteOpen(true);
}

export function closePalette(): void {
  setPaletteOpen(false);
}

export function togglePalette(): void {
  setPaletteOpen(!paletteOpen);
}

export function subscribePalette(listener: () => void): () => void {
  listeners.add(listener);
  return () => listeners.delete(listener);
}

function getPaletteOpen(): boolean {
  return paletteOpen;
}

export function usePaletteOpen(): boolean {
  return useSyncExternalStore(subscribePalette, getPaletteOpen, getPaletteOpen);
}
