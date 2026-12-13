#!/usr/bin/env node
import { cp, mkdir, readFile, rm, stat, writeFile } from 'node:fs/promises';
import { gzipSync } from 'node:zlib';
import { fileURLToPath } from 'node:url';
import path from 'node:path';

const here = path.dirname(fileURLToPath(import.meta.url));
const dist = path.resolve(here, '..', 'dist');
const target = path.resolve(
  here,
  '..', '..',
  'ui.apps', 'src', 'main', 'content', 'jcr_root', 'apps', 'aem-job-manager',
  'clientlibs', 'jobmanager-dashboard',
);

async function copy(relative, destination) {
  const source = path.join(dist, relative);
  try {
    await stat(source);
  } catch {
    throw new Error(`Missing build output: ${path.relative(process.cwd(), source)}`);
  }
  await mkdir(path.dirname(path.join(target, destination)), { recursive: true });
  await cp(source, path.join(target, destination));
  const bytes = await readFile(source);
  console.log(`${destination}: ${(bytes.length / 1024).toFixed(1)} KiB (${(gzipSync(bytes).length / 1024).toFixed(1)} KiB gzip)`);
}

await rm(path.join(target, 'js'), { recursive: true, force: true });
await rm(path.join(target, 'css'), { recursive: true, force: true });
await rm(path.join(target, 'assets'), { recursive: true, force: true });

await copy(path.join('js', 'app.js'), path.join('js', 'app.js'));
await copy(path.join('css', 'app.css'), path.join('css', 'app.css'));

// Optional copies only: each dir owns its own destination subtree (js/, css/ and assets/ were cleared
// above) and nothing per-iteration is shared — so order cannot matter and they can run together. Each
// keeps its own catch so one missing optional dir never aborts the rest.
const optionalDirs = ['assets'];
await Promise.all(optionalDirs.map(async (dir) => {
  try {
    await cp(path.join(dist, dir), path.join(target, dir), { recursive: true });
  } catch {
    // optional
  }
}));

await writeFile(path.join(target, 'js.txt'), '#base=js\napp.js\n');
await writeFile(path.join(target, 'css.txt'), '#base=css\napp.css\n');

console.log(`Clientlib updated: ${path.relative(process.cwd(), target)}`);
