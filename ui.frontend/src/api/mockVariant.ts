
/**
 * Captures the mock variant (`role`, `readonly`) from the query string at
 * bundle evaluation time. `mock.ts` is a lazily-imported chunk, and the app
 * router rewrites the query string with filter state on mount — reading
 * `location.search` from the lazy chunk races that rewrite and intermittently
 * loses the variant under load. This module is side-effect-imported by
 * `client.ts` (static, evaluated before first render), so the capture always
 * happens with the original URL still intact.
 */
const capturedSearch = typeof window !== 'undefined' ? window.location.search : '';

export interface MockVariant {
  role: 'admin' | 'viewer' | 'operator';
  readonly: boolean;
}

let captured: MockVariant | null = null;

export function mockVariant(): MockVariant {
  if (!captured) {
    const params = new URLSearchParams(capturedSearch);
    const role = params.get('role');
    captured = {
      role: role === 'viewer' || role === 'operator' ? role : 'admin',
      readonly: params.get('readonly') === '1',
    };
  }
  return captured;
}
