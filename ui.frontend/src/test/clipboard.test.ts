import { describe, expect, it } from 'vitest';
import { copyText } from '../lib/clipboard';

/** M8: a clipboard write must never throw when the Clipboard API is absent or refuses. */
describe('copyText', () => {
  it('uses the Clipboard API when the origin is secure enough to have it', async () => {
    let written = '';
    const ok = await copyText('https://author.example/content/dashboard.html?scope=all', {
      clipboard: { writeText: async (value: string) => { written = value; } },
    });
    expect(ok).toBe(true);
    expect(written).toContain('dashboard.html');
  });

  it('resolves false when navigator.clipboard is absent', async () => {
    await expect(copyText('http://author:4502/x', { clipboard: undefined })).resolves.toBe(false);
  });

  it('does not reject when the Clipboard API refuses (permission or insecure origin)', async () => {
    const ok = await copyText('http://author:4502/x', {
      clipboard: { writeText: async () => { throw new Error('NotAllowedError'); } },
    });
    expect(ok).toBe(false);
  });
});
