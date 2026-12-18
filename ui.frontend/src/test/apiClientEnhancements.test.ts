import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

/**
 * The #2/#13 client additions: the jobs CSV URL shares the list query mapping, and the Trigger
 * dashboard's three calls (template by job id, template by topic, trigger) hit `/trigger.json`.
 */

type Mock = ReturnType<typeof vi.fn>;

const json = (body: unknown, status = 200): Response =>
  new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } });

const CSRF_URL = '/libs/granite/csrf/token.json';

let fetchMock: Mock;

async function loadClient() {
  vi.resetModules();
  return await import('../api/client');
}

const callUrl = (index: number): string => String(fetchMock.mock.calls[index][0]);
const callInit = (index: number): RequestInit => fetchMock.mock.calls[index][1] as RequestInit;
const headerOf = (index: number, name: string): string | null =>
  new Headers(callInit(index).headers).get(name);

beforeEach(() => {
  fetchMock = vi.fn();
  vi.stubGlobal('fetch', fetchMock);
});

afterEach(() => {
  vi.unstubAllGlobals();
  vi.resetModules();
  window.history.replaceState({}, '', '/');
});

describe('listCsvUrl (#2)', () => {
  it('builds the export URL with the same params the JSON list sends', async () => {
    const api = await loadClient();
    const url = api.listCsvUrl({
      scope: 'all', topics: ['com/acme/import', 'com/acme/export'], states: ['FAILED', 'ACTIVE'],
      q: 'import', range: '24h', limit: 5000, sort: 'created', order: 'desc',
      group: 'fingerprint', fingerprint: 'fp-1',
    });
    expect(url.startsWith(`${api.resolveApiBase()}/list.csv?`)).toBe(true);
    const params = new URL(url, 'http://localhost').searchParams;
    expect(params.get('scope')).toBe('all');
    expect(params.getAll('topic')).toEqual(['com/acme/import', 'com/acme/export']);
    expect(params.getAll('state')).toEqual(['FAILED', 'ACTIVE']);
    expect(params.get('q')).toBe('import');
    expect(params.get('from')).not.toBeNull();
    expect(params.get('limit')).toBe('5000');
    expect(params.get('group')).toBe('fingerprint');
    expect(params.get('fingerprint')).toBe('fp-1');
    expect(params.get('sort')).toBe('created');
    expect(params.get('order')).toBe('desc');
  });

  it('omits the query string when there are no params', async () => {
    const api = await loadClient();
    expect(api.listCsvUrl({})).toBe(`${api.resolveApiBase()}/list.csv`);
  });
});

describe('the trigger endpoint (#13)', () => {
  it('reads a template by job id', async () => {
    const template = {
      jobId: 'job-1', topic: 'com/acme/import', omitted: false,
      entries: [{ key: 'path', value: '/x', valueType: 'string', redacted: false, truncated: false }],
    };
    fetchMock.mockResolvedValueOnce(json(template));
    const api = await loadClient();

    const result = await api.fetchTriggerTemplate('2026/12/job 1');

    expect(result).toEqual(template);
    expect(callUrl(0)).toBe(`${api.resolveApiBase()}/trigger.json?jobId=2026%2F12%2Fjob%201`);
    expect(callInit(0).method ?? 'GET').toBe('GET');
  });

  it('reads the last successful template by topic', async () => {
    fetchMock.mockResolvedValueOnce(json({ jobId: 'job-2', topic: 'com/acme/import', omitted: false, entries: [] }));
    const api = await loadClient();

    const result = await api.fetchTriggerTemplateByTopic('com/acme/import');

    expect(result.jobId).toBe('job-2');
    expect(callUrl(0)).toBe(`${api.resolveApiBase()}/trigger.json?topic=com%2Facme%2Fimport`);
  });

  it('surfaces the NO_SUCCESSFUL_JOB refusal as an ApiError', async () => {
    fetchMock.mockResolvedValueOnce(json(
      { error: { code: 'NO_SUCCESSFUL_JOB', message: 'No successful job.' } }, 404,
    ));
    const api = await loadClient();
    await expect(api.fetchTriggerTemplateByTopic('com/acme/import')).rejects.toMatchObject({
      status: 404, code: 'NO_SUCCESSFUL_JOB', message: 'No successful job.',
    });
  });

  it('posts a trigger command with a CSRF token and returns the created job', async () => {
    fetchMock.mockImplementation(async (input: string) => {
      if (String(input) === CSRF_URL) return json({ token: 'tok-1' });
      return json({ jobId: 'new-job', topic: 'com/acme/import', replayed: false, message: 'Triggered.' });
    });
    const api = await loadClient();

    const result = await api.triggerJob({
      topic: 'com/acme/import',
      params: { path: '/x', delayMs: 5000, enabled: true },
      removeKeys: ['dropMe'],
      templateJobId: 'tpl-1',
      reason: 'after deploy',
      requestId: 'req-1',
    });

    expect(result.jobId).toBe('new-job');
    expect(callUrl(0)).toBe(CSRF_URL);
    expect(callUrl(1)).toBe(`${api.resolveApiBase()}/trigger.json`);
    expect(callInit(1).method).toBe('POST');
    expect(headerOf(1, 'csrf-token')).toBe('tok-1');
    expect(headerOf(1, 'content-type')).toBe('application/json');
    expect(JSON.parse(String(callInit(1).body))).toEqual({
      topic: 'com/acme/import',
      params: { path: '/x', delayMs: 5000, enabled: true },
      removeKeys: ['dropMe'],
      templateJobId: 'tpl-1',
      reason: 'after deploy',
      requestId: 'req-1',
    });
  });

  it('mock mode stubs the trigger calls (dev ?mock)', async () => {
    window.history.replaceState({}, '', '/?mock');
    const api = await loadClient();
    await expect(api.fetchTriggerTemplate('job-1')).rejects.toMatchObject({ code: 'NOT_FOUND' });
    await expect(api.fetchTriggerTemplateByTopic('com/acme/import')).rejects.toMatchObject({
      code: 'NO_SUCCESSFUL_JOB',
    });
    const result = await api.triggerJob({ topic: 'com/acme/import', params: {}, removeKeys: [], reason: 'mock', requestId: 'r' });
    expect(result.topic).toBe('com/acme/import');
    expect(result.replayed).toBe(false);
  });
});
