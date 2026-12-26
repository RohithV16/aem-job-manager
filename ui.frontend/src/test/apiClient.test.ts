import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

/**
 * `api/client.ts`: the one place the console talks HTTP.
 *
 * Every test loads a *fresh* copy of the module, because the module holds two pieces of state that
 * would otherwise leak between tests: the CSRF token cache and the `apiBase` it reads off the page
 * root at import time.
 */

type Mock = ReturnType<typeof vi.fn>;

const json = (body: unknown, status = 200, statusText = 'OK'): Response =>
  new Response(JSON.stringify(body), { status, statusText, headers: { 'Content-Type': 'application/json' } });

const text = (body: string, status: number, statusText = ''): Response =>
  new Response(body, { status, statusText });

const CSRF_URL = '/libs/granite/csrf/token.json';

let fetchMock: Mock;

/** Import the client with empty module state, as a fresh page load would. */
async function loadClient() {
  vi.resetModules();
  return await import('../api/client');
}

const callUrl = (index: number): string => String(fetchMock.mock.calls[index][0]);
const callInit = (index: number): RequestInit => fetchMock.mock.calls[index][1] as RequestInit;
const headerOf = (index: number, name: string): string | null =>
  new Headers(callInit(index).headers).get(name);
const bodyOf = <T>(index: number): T => JSON.parse(String(callInit(index).body)) as T;
const jsonCalls = (): string[] => fetchMock.mock.calls.map((call) => String(call[0]));

beforeEach(() => {
  fetchMock = vi.fn();
  vi.stubGlobal('fetch', fetchMock);
});

afterEach(() => {
  vi.unstubAllGlobals();
  vi.resetModules();
  document.body.innerHTML = '';
  window.history.replaceState({}, '', '/');
});

describe('the API base', () => {
  it('falls back to the shipped page path when the root element is absent', async () => {
    const api = await loadClient();
    expect(api.resolveApiBase()).toBe('/apps/aem-job-manager/content/dashboard/jcr:content/api');
    expect(api.listCsvUrl({})).toBe(`${api.resolveApiBase()}/list.csv`);
    expect(api.attestationCsvUrl()).toBe(`${api.resolveApiBase()}/attestation.csv`);
  });

  it('derives the base from the page path the server stamped on the root', async () => {
    document.body.innerHTML =
      '<div id="aem-job-manager-root" data-page-path="/content/acme/jobs/dashboard/jcr:content/shell"></div>';
    fetchMock.mockResolvedValueOnce(json({ jobs: [] }));
    const api = await loadClient();
    expect(api.resolveApiBase()).toBe('/content/acme/jobs/dashboard/jcr:content/api');

    await api.fetchJobs({});
    // The derived base is what every request is prefixed with.
    expect(callUrl(0)).toBe('/content/acme/jobs/dashboard/jcr:content/api/list.model.json');
  });
});

describe('query serialisation', () => {
  it('writes every filter parameter, repeating the multi-value ones', async () => {
    const api = await loadClient();
    const query = api.jobQueryString({
      scope: 'all', queue: 'main', q: 'imp ort',
      from: '2026-12-01T00:00:00Z', to: '2026-12-02T00:00:00Z',
      limit: 25, cursor: 'c1', sort: 'state', order: 'asc',
      includeDetails: true, group: 'fingerprint', fingerprint: 'fp-1',
      topics: ['com/acme/a', 'com/acme/b'], states: ['FAILED', 'ACTIVE'],
    });
    const params = new URLSearchParams(query);
    expect(params.get('scope')).toBe('all');
    expect(params.get('queue')).toBe('main');
    expect(params.get('q')).toBe('imp ort');
    expect(params.get('from')).toBe('2026-12-01T00:00:00Z');
    expect(params.get('to')).toBe('2026-12-02T00:00:00Z');
    expect(params.get('limit')).toBe('25');
    expect(params.get('cursor')).toBe('c1');
    expect(params.get('sort')).toBe('state');
    expect(params.get('order')).toBe('asc');
    expect(params.get('includeDetails')).toBe('true');
    expect(params.get('group')).toBe('fingerprint');
    expect(params.get('fingerprint')).toBe('fp-1');
    expect(params.getAll('topic')).toEqual(['com/acme/a', 'com/acme/b']);
    expect(params.getAll('state')).toEqual(['FAILED', 'ACTIVE']);
  });

  it('omits empty values and a zero limit rather than sending them', async () => {
    const api = await loadClient();
    expect(api.jobQueryString({})).toBe('');
    expect(api.jobQueryString({ limit: 0, q: '', scope: '' })).toBe('');
  });

  it('drops empty audit filters and keeps a numeric limit', async () => {
    fetchMock.mockResolvedValueOnce(json({ records: [], total: 0, truncated: false }));
    const api = await loadClient();
    await api.fetchAudit({ from: '2026-12-01', action: 'STOP', actor: '', outcome: undefined, limit: 5 });
    const params = new URLSearchParams(callUrl(0).split('?')[1]);
    expect(params.get('from')).toBe('2026-12-01');
    expect(params.get('action')).toBe('STOP');
    expect(params.get('limit')).toBe('5');
    expect(params.has('actor')).toBe(false);
    expect(params.has('outcome')).toBe(false);
  });

  it('builds the CSV export URL from the same filters', async () => {
    const api = await loadClient();
    const url = api.auditCsvUrl({ action: 'REMOVE', actor: 'admin' });
    expect(url).toBe(`${api.resolveApiBase()}/audit.csv?action=REMOVE&actor=admin`);
  });
});

describe('read requests', () => {
  it('asks for JSON, same-origin credentials and no CSRF token', async () => {
    fetchMock.mockResolvedValueOnce(json({ instanceId: 'i', capabilities: {} }));
    const api = await loadClient();
    await api.fetchMeta();

    expect(jsonCalls()).toEqual([`${api.resolveApiBase()}/meta.model.json`]);
    expect(headerOf(0, 'accept')).toBe('application/json');
    expect(headerOf(0, 'csrf-token')).toBeNull();
    expect(callInit(0).credentials).toBe('same-origin');
    expect(callInit(0).method).toBeUndefined();
  });

  it('forwards the caller’s abort signal to fetch, alongside the request timeout', async () => {
    fetchMock.mockResolvedValueOnce(json({ jobs: [] }));
    const api = await loadClient();
    const controller = new AbortController();
    const pending = api.fetchJobs({ scope: 'custom' }, controller.signal);
    await pending;
    const signal = callInit(0).signal as AbortSignal;
    expect(signal).toBeInstanceOf(AbortSignal);
    expect(signal.aborted).toBe(false);
  });

  it('resolves the page path lazily when the root appears after the module loads', async () => {
    const api = await loadClient();
    // The clientlib runs from <head>, before the root div exists; the first request must still
    // find the server-stamped page path instead of falling back to the shipped one.
    document.body.innerHTML =
      '<div id="aem-job-manager-root" data-page-path="/content/acme/jobs/dashboard/jcr:content/shell"></div>';
    fetchMock.mockResolvedValueOnce(json({ jobs: [] }));
    await api.fetchJobs({});
    expect(callUrl(0)).toBe('/content/acme/jobs/dashboard/jcr:content/api/list.model.json');
    expect(api.resolveApiBase()).toBe('/content/acme/jobs/dashboard/jcr:content/api');
  });

  it('percent-encodes a job id that carries path separators', async () => {
    fetchMock.mockResolvedValueOnce(json({ id: '2026/12/11/job_1' }));
    const api = await loadClient();
    await api.fetchJob('2026/12/11/job_1');
    expect(callUrl(0)).toBe(`${api.resolveApiBase()}/detail.model.json?id=2026%2F12%2F11%2Fjob_1`);
  });

  it('sends the scope and topics the statistics endpoint understands', async () => {
    fetchMock.mockResolvedValueOnce(json({ overall: {}, topics: [] }));
    const api = await loadClient();
    await api.fetchStats({ scope: 'ootb', topics: ['com/acme/a'] });
    expect(callUrl(0)).toBe(`${api.resolveApiBase()}/stats.model.json?scope=ootb&topic=com%2Facme%2Fa`);
  });

  it('encodes a quarantine fingerprint only when one is given', async () => {
    fetchMock.mockResolvedValueOnce(json({ records: [] }));
    const api = await loadClient();
    await api.fetchQuarantine();
    expect(callUrl(0)).toBe(`${api.resolveApiBase()}/quarantine`);

    fetchMock.mockResolvedValueOnce(json({ records: [] }));
    await api.fetchQuarantine('fp 1/2');
    expect(callUrl(1)).toBe(`${api.resolveApiBase()}/quarantine?fingerprint=fp%201%2F2`);

    fetchMock.mockResolvedValueOnce(json({ id: 'q1' }));
    await api.fetchQuarantineRecord('q 1');
    expect(callUrl(2)).toBe(`${api.resolveApiBase()}/quarantine?id=q%201`);
  });

  it('addresses each remaining model exporter by its own path', async () => {
    const api = await loadClient();
    const endpoints: Array<[string, () => Promise<unknown>]> = [
      ['/queue.model.json', () => api.fetchQueue()],
      ['/diagnostics.model.json', () => api.fetchDiagnostics()],
      ['/health.model.json', () => api.fetchHealth()],
    ];
    for (const [path, call] of endpoints) {
      fetchMock.mockResolvedValueOnce(json({}));
      await call();
      expect(jsonCalls().at(-1)).toBe(`${api.resolveApiBase()}${path}`);
    }
    // Every read is a GET: none of them may have asked for a CSRF token.
    expect(jsonCalls().filter((url) => url.includes('csrf'))).toHaveLength(0);
  });
});

describe('write requests', () => {
  /** One CSRF token, then whatever the caller wants for the write itself. */
  function stubWrite(write: (url: string, init: RequestInit) => Response, token = 'tok-1') {
    fetchMock.mockImplementation(async (input: string, init: RequestInit) => {
      if (String(input) === CSRF_URL) return json({ token });
      return write(String(input), init);
    });
  }

  it('fetches a CSRF token, then posts JSON with it', async () => {
    stubWrite(() => json({ results: [], success: true, message: 'ok' }));
    const api = await loadClient();
    await api.postAction('STOP', ['job-1', 'job-2'], 'vendor incident',
      { requestId: 'rid-1', dryRun: true });

    expect(jsonCalls()).toEqual([CSRF_URL, `${api.resolveApiBase()}/action`]);
    expect(callInit(1).method).toBe('POST');
    expect(headerOf(1, 'csrf-token')).toBe('tok-1');
    expect(headerOf(1, 'content-type')).toBe('application/json');
    expect(bodyOf(1)).toEqual({
      action: 'STOP', jobIds: ['job-1', 'job-2'], reason: 'vendor incident',
      requestId: 'rid-1', dryRun: true,
    });
  });

  it('reuses one token across two writes inside the window', async () => {
    stubWrite(() => json({ success: true, results: [], message: 'ok' }));
    const api = await loadClient();
    await api.postAction('STOP', ['job-1'], 'why');
    await api.postAction('RETRY', ['job-2'], 'why not');

    expect(jsonCalls().filter((url) => url === CSRF_URL)).toHaveLength(1);
    expect(headerOf(2, 'csrf-token')).toBe('tok-1');
  });

  it('refreshes the token once after a 403 and replays the request', async () => {
    let tokens = 0;
    let writes = 0;
    fetchMock.mockImplementation(async (input: string) => {
      if (String(input) === CSRF_URL) {
        tokens += 1;
        return json({ token: `tok-${tokens}` });
      }
      writes += 1;
      if (writes === 1) return json({ error: { code: 'CSRF_INVALID' } }, 403, 'Forbidden');
      return json({ success: true, results: [], message: 'ok' });
    });
    const api = await loadClient();
    const result = await api.postAction('STOP', ['job-1'], 'why');

    expect(result.success).toBe(true);
    // Two attempts, each with its own freshly minted token.
    expect(writes).toBe(2);
    expect(tokens).toBe(2);
    expect(headerOf(1, 'csrf-token')).toBe('tok-1');
    expect(headerOf(3, 'csrf-token')).toBe('tok-2');
  });

  it('does not replay a JSON authorization refusal', async () => {
    let writes = 0;
    stubWrite(() => {
      writes += 1;
      return json({ error: { code: 'FORBIDDEN', message: 'That write is not allowed.' } }, 403, 'Forbidden');
    });
    const api = await loadClient();

    await expect(api.postAction('REMOVE', ['job-1'], 'cleanup')).rejects.toMatchObject({
      name: 'Error', status: 403, code: 'FORBIDDEN', message: 'That write is not allowed.',
    });
    expect(writes).toBe(1);
  });

  it('sends a dry-run plan with an empty reason and the dryRun flag', async () => {
    stubWrite(() => json({ action: 'RETRY', dryRun: true, items: [], allowed: 0, blocked: 0 }));
    const api = await loadClient();
    await api.planAction('RETRY', ['job-1']);

    expect(jsonCalls()[1]).toBe(`${api.resolveApiBase()}/action`);
    expect(bodyOf(1)).toEqual({ action: 'RETRY', jobIds: ['job-1'], reason: '', dryRun: true });
  });

  it('posts each remaining write to its own resource with its own method', async () => {
    stubWrite(() => json({}));
    const api = await loadClient();
    const writes: Array<[() => Promise<unknown>, string, string, unknown]> = [
      [() => api.redrive('q-1', 'replay'), '/quarantine', 'POST', { id: 'q-1', reason: 'replay' }],
      [() => api.redrive('q-1', 'replay', 'req-123'), '/quarantine', 'POST',
        { id: 'q-1', reason: 'replay', requestId: 'req-123' }],
      [() => api.grantElevation(30, 'incident', 'INC-1'), '/elevation', 'POST',
        { minutes: 30, reason: 'incident', ticket: 'INC-1' }],
      [() => api.revokeElevation(), '/elevation', 'DELETE', undefined],
    ];
    for (const [call, path, method, body] of writes) {
      const before = fetchMock.mock.calls.length;
      await call();
      // A write always costs one token fetch plus the request itself (the token is cached after the
      // first, but its position varies, so locate the write by path).
      const write = fetchMock.mock.calls
        .map((entry, index) => ({ index, url: String(entry[0]) }))
        .filter((entry) => entry.index >= before && entry.url.endsWith(path))
        .at(-1);
      expect(write, `${method} ${path}`).toBeDefined();
      expect(callInit(write!.index).method).toBe(method);
      if (body === undefined) {
        expect(callInit(write!.index).body).toBeUndefined();
      } else {
        expect(bodyOf(write!.index)).toEqual(body);
      }
      expect(headerOf(write!.index, 'csrf-token')).toBe('tok-1');
    }
  });
});

describe('error envelopes', () => {
  it('turns the server’s error object into a typed error', async () => {
    fetchMock.mockResolvedValueOnce(
      json({ error: { code: 'FORBIDDEN', message: 'You are not a member of a console group.' } }, 403, 'Forbidden'),
    );
    const api = await loadClient();
    const error = await api.fetchMeta().catch((thrown: unknown) => thrown);
    expect(error).toBeInstanceOf(api.ApiError);
    expect(error).toMatchObject({
      status: 403, code: 'FORBIDDEN', message: 'You are not a member of a console group.',
    });
    // A refused GET is final: no retry, no second request.
    expect(fetchMock).toHaveBeenCalledTimes(1);
  });

  it('reports a 401 as an expired session so the shell can offer a sign-in', async () => {
    fetchMock.mockResolvedValueOnce(json({}, 401, 'Unauthorized'));
    const api = await loadClient();
    await expect(api.fetchHealth()).rejects.toMatchObject({ status: 401, code: 'SESSION_EXPIRED' });
  });

  it('turns an HTML login page into SESSION_EXPIRED instead of an empty body', async () => {
    fetchMock.mockResolvedValueOnce(new Response('<html>login</html>', {
      status: 200, headers: { 'content-type': 'text/html' },
    }));
    const api = await loadClient();
    await expect(api.fetchJobs({})).rejects.toMatchObject({ status: 401, code: 'SESSION_EXPIRED' });
  });

  it('treats a redirected response as an expired session', async () => {
    const response = json({ jobs: [] });
    Object.defineProperty(response, 'redirected', { value: true });
    fetchMock.mockResolvedValueOnce(response);
    const api = await loadClient();
    await expect(api.fetchJobs({})).rejects.toMatchObject({ status: 401, code: 'SESSION_EXPIRED' });
  });

  it('notifies session-expired listeners when a request loses its login', async () => {
    fetchMock.mockResolvedValueOnce(new Response('<html>login</html>', {
      status: 200, headers: { 'content-type': 'text/html' },
    }));
    const api = await loadClient();
    const listener = vi.fn();
    const unsubscribe = api.onSessionExpired(listener);
    await expect(api.fetchMeta()).rejects.toMatchObject({ status: 401, code: 'SESSION_EXPIRED' });
    expect(listener).toHaveBeenCalledTimes(1);
    unsubscribe();
  });

  it('times out a fetch that never settles instead of holding the caller forever', async () => {
    vi.useFakeTimers();
    fetchMock.mockReturnValue(new Promise(() => undefined));
    const api = await loadClient();
    const pending = api.fetchJobs({});
    const expectation = expect(pending).rejects.toMatchObject({ status: 0, code: 'REQUEST_TIMEOUT' });
    await vi.advanceTimersByTimeAsync(api.REQUEST_TIMEOUT_MS);
    await expectation;
    vi.useRealTimers();
  });

  it('keeps the timeout alive while reading a stalled response body', async () => {
    vi.useFakeTimers();
    let signal: AbortSignal | undefined;
    const response = {
      status: 200,
      ok: true,
      redirected: false,
      statusText: 'OK',
      headers: new Headers({ 'content-type': 'application/json' }),
      text: () => new Promise<string>(() => undefined),
    } as unknown as Response;
    fetchMock.mockImplementation((_url: string, init: RequestInit) => {
      signal = init.signal as AbortSignal;
      return Promise.resolve(response);
    });
    try {
      const api = await loadClient();
      const pending = api.fetchJobs({});
      const expectation = expect(pending).rejects.toMatchObject({ status: 0, code: 'REQUEST_TIMEOUT' });
      await vi.advanceTimersByTimeAsync(api.REQUEST_TIMEOUT_MS);
      await expectation;
      expect(signal?.aborted).toBe(true);
    } finally {
      vi.useRealTimers();
    }
  });

  it('keeps the timeout alive while reading a stalled CSRF token body', async () => {
    vi.useFakeTimers();
    let signal: AbortSignal | undefined;
    const response = {
      status: 200,
      ok: true,
      redirected: false,
      statusText: 'OK',
      headers: new Headers({ 'content-type': 'application/json' }),
      text: () => new Promise<string>(() => undefined),
    } as unknown as Response;
    fetchMock.mockImplementation((_url: string, init: RequestInit) => {
      signal = init.signal as AbortSignal;
      return Promise.resolve(response);
    });
    try {
      const api = await loadClient();
      const pending = api.postAction('STOP', ['job-1'], 'why');
      const expectation = expect(pending).rejects.toMatchObject({ status: 0, code: 'REQUEST_TIMEOUT' });
      await vi.advanceTimersByTimeAsync(api.REQUEST_TIMEOUT_MS);
      await expectation;
      expect(signal?.aborted).toBe(true);
    } finally {
      vi.useRealTimers();
    }
  });

  it('falls back to the status line when the body is not JSON', async () => {
    fetchMock.mockResolvedValueOnce(text('<html>Service Unavailable</html>', 503, 'Service Unavailable'));
    const api = await loadClient();
    await expect(api.fetchQueue()).rejects.toMatchObject({
      status: 503, code: 'HTTP_503', message: 'Service Unavailable',
    });
  });

  it('classifies a 401 CSRF token response as SESSION_EXPIRED and notifies listeners', async () => {
    fetchMock.mockResolvedValueOnce(json({}, 401, 'Unauthorized'));
    const api = await loadClient();
    const listener = vi.fn();
    api.onSessionExpired(listener);

    await expect(api.postAction('STOP', ['job-1'], 'why')).rejects.toMatchObject({
      status: 401, code: 'SESSION_EXPIRED',
    });
    expect(listener).toHaveBeenCalledTimes(1);
    expect(fetchMock).toHaveBeenCalledTimes(1);
  });

  it('classifies an HTML login page from the CSRF endpoint as SESSION_EXPIRED', async () => {
    fetchMock.mockResolvedValueOnce(new Response('<html>login</html>', {
      status: 200, headers: { 'content-type': 'text/html' },
    }));
    const api = await loadClient();
    const listener = vi.fn();
    api.onSessionExpired(listener);

    await expect(api.postAction('STOP', ['job-1'], 'why')).rejects.toMatchObject({
      status: 401, code: 'SESSION_EXPIRED',
    });
    expect(listener).toHaveBeenCalledTimes(1);
    expect(fetchMock).toHaveBeenCalledTimes(1);
  });

  it('classifies a redirected CSRF token response as SESSION_EXPIRED', async () => {
    const response = json({ token: 'tok-1' });
    Object.defineProperty(response, 'redirected', { value: true });
    fetchMock.mockResolvedValueOnce(response);
    const api = await loadClient();
    const listener = vi.fn();
    api.onSessionExpired(listener);

    await expect(api.postAction('STOP', ['job-1'], 'why')).rejects.toMatchObject({
      status: 401, code: 'SESSION_EXPIRED',
    });
    expect(listener).toHaveBeenCalledTimes(1);
    expect(fetchMock).toHaveBeenCalledTimes(1);
  });

  it('refuses to write without a usable CSRF token', async () => {
    fetchMock.mockResolvedValueOnce(json({}, 500, 'Server Error'));
    const api = await loadClient();
    await expect(api.postAction('STOP', ['job-1'], 'why')).rejects.toMatchObject({
      status: 500, code: 'CSRF_UNAVAILABLE',
    });

    fetchMock.mockResolvedValueOnce(json({}));
    await expect(api.postAction('STOP', ['job-1'], 'why')).rejects.toMatchObject({
      status: 500, code: 'CSRF_UNAVAILABLE', message: 'AEM returned an empty CSRF token.',
    });
  });

  it('refuses to write when the CSRF endpoint answers with non-JSON', async () => {
    // A JSON content-type with an unparseable body: a 200 without one is the login page,
    // which the client (correctly) reads as an expired session instead.
    fetchMock.mockResolvedValueOnce(new Response('not json', {
      status: 200, statusText: 'OK', headers: { 'content-type': 'application/json' },
    }));
    const api = await loadClient();
    await expect(api.postAction('STOP', ['job-1'], 'why')).rejects.toMatchObject({
      status: 200, code: 'CSRF_UNAVAILABLE', message: 'Could not obtain a CSRF token.',
    });
  });

  it('reports a malformed JSON body on an otherwise successful response', async () => {
    fetchMock.mockResolvedValueOnce(new Response('{broken', {
      status: 200, statusText: 'OK', headers: { 'content-type': 'application/json' },
    }));
    const api = await loadClient();
    await expect(api.fetchJobs({})).rejects.toMatchObject({
      status: 200, code: 'MALFORMED_RESPONSE',
    });
  });

  it('falls back to a generic message when an error body has no status text', async () => {
    fetchMock.mockResolvedValueOnce(text('oops', 502, ''));
    const api = await loadClient();
    await expect(api.fetchJobs({})).rejects.toMatchObject({
      status: 502, code: 'HTTP_502', message: 'The request failed.',
    });
  });

  it('rejects with an AbortError when the caller aborts with a non-Error reason', async () => {
    const api = await loadClient();
    const controller = new AbortController();
    fetchMock.mockImplementation(() => new Promise(() => undefined));
    const pending = api.fetchJobs({}, controller.signal);
    controller.abort('stop' as unknown as Error);
    await expect(pending).rejects.toMatchObject({ name: 'AbortError' });
  });
});

describe('the rolling job window', () => {
  it('resolves a relative range to an absolute from at request time', async () => {
    fetchMock.mockResolvedValueOnce(json({ jobs: [] }));
    const api = await loadClient();
    const before = Date.now();
    await api.fetchJobs({ range: '24h' });
    const params = new URLSearchParams(callUrl(0).split('?')[1]);
    const from = Date.parse(params.get('from') ?? '');
    expect(Number.isFinite(from)).toBe(true);
    expect(from).toBeLessThanOrEqual(before);
    expect(from).toBeGreaterThan(before - 24 * 60 * 60_000 - 5_000);
    // The relative range itself never travels: the server only understands instants.
    expect(params.has('range')).toBe(false);
  });

  it('leaves an absolute window untouched', async () => {
    const api = await loadClient();
    const params = { from: '2026-12-01T00:00:00Z', range: '7d' };
    expect(api.resolveJobWindow(params)).toBe(params);
    expect(api.resolveJobWindow({})).toEqual({});
  });
});

describe('shared views', () => {
  function stubWrite(write: (url: string, init: RequestInit) => Response, token = 'tok-1') {
    fetchMock.mockImplementation(async (input: string, init: RequestInit) => {
      if (String(input) === CSRF_URL) return json({ token });
      return write(String(input), init);
    });
  }

  it('reads the shared views and tolerates a payload without the list', async () => {
    const api = await loadClient();
    fetchMock.mockResolvedValueOnce(json({ views: [{ id: 'v1', name: 'One' }] }));
    await expect(api.listSharedViews()).resolves.toEqual([{ id: 'v1', name: 'One' }]);
    expect(callUrl(0)).toBe(`${api.resolveApiBase()}/views.json`);

    fetchMock.mockResolvedValueOnce(json({}));
    await expect(api.listSharedViews()).resolves.toEqual([]);
  });

  it('saves and deletes a shared view by id', async () => {
    stubWrite(() => json({ id: 'v1', name: 'One' }));
    const api = await loadClient();
    await api.saveSharedView({ id: 'v1', name: 'One', filters: '{}' });
    expect(callUrl(1)).toBe(`${api.resolveApiBase()}/views.json`);
    expect(callInit(1).method).toBe('POST');
    expect(bodyOf(1)).toEqual({ id: 'v1', name: 'One', filters: '{}' });

    await api.deleteSharedView('v 1');
    expect(callUrl(2)).toBe(`${api.resolveApiBase()}/views.json?id=v%201`);
    expect(callInit(2).method).toBe('DELETE');
  });
});

describe('request ids', () => {
  it('uses the platform UUID when the browser has one', async () => {
    const randomUUID = vi.fn(() => '1f0e5b9a-0000-4000-8000-000000000000');
    vi.stubGlobal('crypto', { randomUUID });
    const api = await loadClient();
    expect(api.newRequestId()).toBe('1f0e5b9a-0000-4000-8000-000000000000');
    expect(randomUUID).toHaveBeenCalled();
  });

  it('mints a v4-shaped id when crypto.randomUUID is missing (plain HTTP)', async () => {
    vi.stubGlobal('crypto', {});
    const api = await loadClient();
    const id = api.newRequestId();
    // The shape is what the server validates: version 4, variant 8-b.
    expect(id).toMatch(/^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/);
    expect(api.newRequestId()).not.toBe(id);
  });

  it('uses getRandomValues when randomUUID is unavailable', async () => {
    vi.stubGlobal('crypto', {
      getRandomValues: (bytes: Uint8Array) => {
        bytes.fill(0xab);
        return bytes;
      },
    });
    const api = await loadClient();
    const id = api.newRequestId();
    expect(id).toMatch(/^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/);
  });

});

describe('CSV downloads', () => {
  function csvResponse(blob = new Blob(['a,b\n']), ok = true, status = 200) {
    return {
      ok, status, statusText: ok ? 'OK' : 'Forbidden',
      headers: { get: (name: string) => name.toLowerCase() === 'content-type' ? 'text/csv; charset=utf-8' : null },
      blob: async () => blob,
      json: async () => ({ error: { message: 'Not allowed' } }),
    };
  }

  it('downloads through fetch and clicks a temporary anchor', async () => {
    const api = await loadClient();
    fetchMock.mockResolvedValueOnce(csvResponse());
    const click = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => undefined);
    const createObjectURL = vi.fn(() => 'blob:test');
    const revokeObjectURL = vi.fn();
    vi.stubGlobal('URL', { ...URL, createObjectURL, revokeObjectURL });
    try {
      await api.downloadCsv('/api/list.csv', 'jobs.csv');
      expect(fetchMock).toHaveBeenCalledWith(
        '/api/list.csv',
        { credentials: 'same-origin', signal: expect.any(AbortSignal) },
      );
      expect(createObjectURL).toHaveBeenCalled();
      expect(click).toHaveBeenCalled();
    } finally {
      click.mockRestore();
    }
  });

  it('reports a JSON error message from a failed export', async () => {
    const api = await loadClient();
    fetchMock.mockResolvedValueOnce({
      ok: false, status: 403, statusText: 'Forbidden', redirected: false,
      headers: { get: () => 'application/json' },
      json: async () => ({ error: { message: 'Not allowed' } }),
    });
    await expect(api.downloadCsv('/api/list.csv', 'jobs.csv')).rejects.toThrow('Not allowed');
  });

  it('times out a stalled export instead of hanging the caller', async () => {
    vi.useFakeTimers();
    fetchMock.mockReturnValue(new Promise(() => undefined));
    try {
      const api = await loadClient();
      const pending = api.downloadCsv('/api/list.csv', 'jobs.csv');
      const expectation = expect(pending).rejects.toMatchObject({ status: 0, code: 'REQUEST_TIMEOUT' });
      await vi.advanceTimersByTimeAsync(api.REQUEST_TIMEOUT_MS);
      await expectation;
    } finally {
      vi.useRealTimers();
    }
  });

  it('keeps the timeout alive while reading a stalled CSV body', async () => {
    vi.useFakeTimers();
    let signal: AbortSignal | undefined;
    fetchMock.mockImplementation((_url: string, init: RequestInit) => {
      signal = init.signal as AbortSignal;
      return Promise.resolve({
        ok: true, status: 200, statusText: 'OK', redirected: false,
        headers: { get: () => 'text/csv' },
        blob: () => new Promise<Blob>(() => undefined),
      });
    });
    try {
      const api = await loadClient();
      const pending = api.downloadCsv('/api/list.csv', 'jobs.csv');
      const expectation = expect(pending).rejects.toMatchObject({ status: 0, code: 'REQUEST_TIMEOUT' });
      await vi.advanceTimersByTimeAsync(api.REQUEST_TIMEOUT_MS);
      await expectation;
      expect(signal?.aborted).toBe(true);
    } finally {
      vi.useRealTimers();
    }
  });

  it('keeps the timeout alive while reading a stalled error body', async () => {
    vi.useFakeTimers();
    fetchMock.mockResolvedValueOnce({
      ok: false, status: 500, statusText: 'Server Error', redirected: false,
      headers: { get: () => 'application/json' },
      json: () => new Promise(() => undefined),
    });
    try {
      const api = await loadClient();
      const pending = api.downloadCsv('/api/list.csv', 'jobs.csv');
      const expectation = expect(pending).rejects.toMatchObject({ status: 0, code: 'REQUEST_TIMEOUT' });
      await vi.advanceTimersByTimeAsync(api.REQUEST_TIMEOUT_MS);
      await expectation;
    } finally {
      vi.useRealTimers();
    }
  });

  it('keeps the timeout alive while reading a stalled non-CSV body', async () => {
    vi.useFakeTimers();
    fetchMock.mockResolvedValueOnce({
      ok: true, status: 200, statusText: 'OK', redirected: false,
      headers: { get: () => 'text/html' },
      text: () => new Promise(() => undefined),
    });
    try {
      const api = await loadClient();
      const pending = api.downloadCsv('/api/list.csv', 'jobs.csv');
      const expectation = expect(pending).rejects.toMatchObject({ status: 0, code: 'REQUEST_TIMEOUT' });
      await vi.advanceTimersByTimeAsync(api.REQUEST_TIMEOUT_MS);
      await expectation;
    } finally {
      vi.useRealTimers();
    }
  });

  it('classifies a 401 export as SESSION_EXPIRED and notifies listeners', async () => {
    const api = await loadClient();
    const listener = vi.fn();
    const unsubscribe = api.onSessionExpired(listener);
    fetchMock.mockResolvedValueOnce({
      ok: false, status: 401, statusText: 'Unauthorized', redirected: false,
      headers: { get: () => 'application/json' },
      json: async () => ({ error: { message: 'Not signed in' } }),
    });
    await expect(api.downloadCsv('/api/list.csv', 'jobs.csv'))
      .rejects.toMatchObject({ status: 401, code: 'SESSION_EXPIRED' });
    expect(listener).toHaveBeenCalledTimes(1);
    unsubscribe();
  });

  it('classifies a redirected export as SESSION_EXPIRED', async () => {
    const api = await loadClient();
    const listener = vi.fn();
    const unsubscribe = api.onSessionExpired(listener);
    fetchMock.mockResolvedValueOnce({
      ok: true, status: 200, statusText: 'OK', redirected: true,
      headers: { get: () => 'text/csv' },
      blob: async () => new Blob(['a,b\n']),
    });
    await expect(api.downloadCsv('/api/list.csv', 'jobs.csv'))
      .rejects.toMatchObject({ status: 401, code: 'SESSION_EXPIRED' });
    expect(listener).toHaveBeenCalledTimes(1);
    unsubscribe();
  });

  it('classifies an HTML login page export as SESSION_EXPIRED', async () => {
    const api = await loadClient();
    const listener = vi.fn();
    const unsubscribe = api.onSessionExpired(listener);
    fetchMock.mockResolvedValueOnce({
      ok: true, status: 200, statusText: 'OK', redirected: false,
      headers: { get: () => 'text/html' },
      text: async () => '<html><body>Please login</body></html>',
    });
    await expect(api.downloadCsv('/api/list.csv', 'jobs.csv'))
      .rejects.toMatchObject({ status: 401, code: 'SESSION_EXPIRED' });
    expect(listener).toHaveBeenCalledTimes(1);
    unsubscribe();
  });

  it('rejects a successful response that is neither CSV nor a login page', async () => {
    const api = await loadClient();
    fetchMock.mockResolvedValueOnce({
      ok: true, status: 200, statusText: 'OK', redirected: false,
      headers: { get: () => 'application/json' },
      text: async () => '{"jobs":[]}',
    });
    await expect(api.downloadCsv('/api/list.csv', 'jobs.csv')).rejects.toThrow(/session may have expired/);
  });
});

describe('mock mode', () => {
  beforeEach(() => {
    window.history.replaceState({}, '', '/?mock=1');
  });

  it('only reads the mock flag in a development build', async () => {
    const api = await loadClient();
    expect(api.isMockMode('?mock=1', true)).toBe(true);
    expect(api.isMockMode('?mock=1', false)).toBe(false);
    expect(api.isMockMode('?other=1', true)).toBe(false);
  });

  it('is detected from the query string and answers reads locally', async () => {
    const api = await loadClient();
    expect(api.isMockMode()).toBe(true);

    const meta = await api.fetchMeta();
    expect(meta.instanceId).toBe('local-mock');
    const page = await api.fetchJobs({ scope: 'custom', limit: 2 });
    expect(page.jobs.length).toBeGreaterThan(0);
    expect(page.pagination.returned).toBeLessThanOrEqual(2);
    expect((await api.fetchJob(page.jobs[0].id)).id).toBe(page.jobs[0].id);
    expect((await api.fetchStats({ scope: 'custom' })).topics.length).toBeGreaterThan(0);
    expect((await api.fetchAudit({ limit: 1 })).records).toHaveLength(1);
    // One parked record per FAILED fixture.
    expect((await api.fetchQuarantine()).records).toHaveLength(3);
    expect((await api.fetchQueue()).queues.length).toBeGreaterThan(0);
    expect((await api.fetchDiagnostics()).instanceId).toBe('mock-instance');
    expect((await api.fetchHealth()).status).toBe('UP');

    // Nothing left the browser.
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it('answers writes locally, including elevation, quarantine and redrive', async () => {
    const api = await loadClient();

    const action = await api.postAction('STOP', ['job-1'], 'why');
    expect(action.success).toBe(true);
    expect(action.results[0].outcome).toBe('STOPPED');
    expect((await api.planAction('RETRY', ['job-1'])).dryRun).toBe(true);
    expect(await api.revokeElevation()).toEqual({ changed: true });
    expect((await api.grantElevation(10, 'why', 'T-1')).changed).toBe(true);

    expect((await api.fetchQuarantineRecord('quarantine-1')).jobId).toBe('job-0004-import');
    await expect(api.fetchQuarantineRecord('q-1')).rejects.toThrow('No quarantine record in mock mode.');
    const redriven = await api.redrive('quarantine-1', 'why');
    expect(redriven.outcome).toBe('REQUEUED');
    expect(redriven.jobId).toBe('job-0004-import-redriven');
    expect(fetchMock).not.toHaveBeenCalled();
  });

  it('answers shared views locally', async () => {
    const api = await loadClient();

    const views = await api.listSharedViews();
    expect(Array.isArray(views)).toBe(true);
    const saved = await api.saveSharedView({ id: 'mock-view', name: 'Mock view', filters: '{}' });
    expect(saved.name).toBe('Mock view');
    expect((await api.listSharedViews()).some((view) => view.id === 'mock-view')).toBe(true);
    expect((await api.deleteSharedView('mock-view')).deleted).toBe(true);
    expect((await api.deleteSharedView('mock-view')).deleted).toBe(false);
    expect(fetchMock).not.toHaveBeenCalled();
  });
});

describe('/17/19 shared CSRF, meta csrfTokenUrl and rate-limit classification', () => {
  it('aborting one caller does not abort the shared CSRF fetch for another write', async () => {
    let releaseToken: (() => void) | undefined;
    const tokenGate = new Promise<void>((resolve) => { releaseToken = resolve; });
    fetchMock.mockImplementation(async (input: string, init: RequestInit) => {
      if (String(input) === CSRF_URL) {
        await tokenGate;
        return json({ token: 'tok-shared' });
      }
      if (init.signal?.aborted) throw new DOMException('aborted', 'AbortError');
      return json({ ok: true });
    });
    const api = await loadClient();
    const first = new AbortController();
    const p1 = api.postAction('STOP', ['job-1'], 'reason', { signal: first.signal });
    const p2 = api.postAction('RETRY', ['job-2'], 'reason');
    first.abort();
    releaseToken?.();
    await expect(p2).resolves.toEqual({ ok: true });
    await expect(p1).rejects.toThrow();
  });

  it('initialises the CSRF URL from Meta with same-origin validation', async () => {
    fetchMock.mockImplementation(async (input: string) => {
      if (String(input).endsWith('/meta.model.json')) {
        return json({ csrfTokenUrl: '/system/csrf/token.json' });
      }
      if (String(input) === '/system/csrf/token.json') return json({ token: 'tok-meta' });
      return json({ ok: true });
    });
    const api = await loadClient();
    await api.fetchMeta();
    expect(api.resolveCsrfTokenUrl()).toBe('/system/csrf/token.json');
    await api.postAction('STOP', ['job-1'], 'reason');
    expect(callUrl(1)).toBe('/system/csrf/token.json');

    api.setCsrfTokenUrl('https://evil.example.test/token.json');
    expect(api.resolveCsrfTokenUrl()).toBe(CSRF_URL);
    api.setCsrfTokenUrl('javascript:alert(1)');
    expect(api.resolveCsrfTokenUrl()).toBe(CSRF_URL);
  });

  it('classifies 429 distinctly', async () => {
    const api = await loadClient();
    const error = new api.ApiError(429, 'TOO_MANY_REQUESTS', 'rate limited');
    expect(api.isRateLimitError(error)).toBe(true);
    expect(api.isRateLimitError(new api.ApiError(503, 'UNAVAILABLE', 'down'))).toBe(false);
    expect(api.isRateLimitError(new Error('nope'))).toBe(false);
  });
});
