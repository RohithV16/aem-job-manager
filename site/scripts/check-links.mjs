import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const siteRoot = path.resolve(__dirname, '..');
const distRoot = path.join(siteRoot, 'dist');

function normalizeBase(value) {
  let base = String(value || '/').trim();
  if (!base.startsWith('/')) base = `/${base}`;
  if (!base.endsWith('/')) base = `${base}/`;
  return base;
}
const base = normalizeBase(process.env.SITE_BASE || '/');

function walk(dir) {
  const out = [];
  for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
    const abs = path.join(dir, entry.name);
    if (entry.isDirectory()) out.push(...walk(abs));
    else out.push(abs);
  }
  return out;
}
const HTML_ENTITIES = {
  '&amp;': '&',
  '&quot;': '"',
  '&#39;': "'",
  '&lt;': '<',
  '&gt;': '>',
};
function decodeEntities(value) {
  return value.replace(/&(?:amp|quot|#39|lt|gt);/g, (entity) => HTML_ENTITIES[entity]);
}
function stripTagBlock(html, tagName) {
  const lower = html.toLowerCase();
  const openToken = `<${tagName}`;
  const closeToken = `</${tagName}`;
  let out = '';
  let cursor = 0;
  while (cursor < html.length) {
    const start = lower.indexOf(openToken, cursor);
    if (start === -1) {
      out += html.slice(cursor);
      break;
    }
    const afterName = html[start + openToken.length];
    if (afterName && !/[\s>/]/.test(afterName)) {
      out += html.slice(cursor, start + openToken.length);
      cursor = start + openToken.length;
      continue;
    }
    out += html.slice(cursor, start);
    const openEnd = html.indexOf('>', start + openToken.length);
    if (openEnd === -1) break;
    const closeStart = lower.indexOf(closeToken, openEnd + 1);
    if (closeStart === -1) break;
    const closeEnd = html.indexOf('>', closeStart + closeToken.length);
    if (closeEnd === -1) break;
    cursor = closeEnd + 1;
  }
  return out;
}
function stripNonMarkup(html) {
  return stripTagBlock(stripTagBlock(html, 'script'), 'style');
}
function candidateFiles(pathname) {
  const clean = pathname.replace(/^\/+/, '');
  const direct = path.join(distRoot, clean);
  const candidates = [];
  if (!clean || pathname.endsWith('/')) candidates.push(path.join(direct, 'index.html'));
  else {
    candidates.push(direct);
    candidates.push(path.join(direct, 'index.html'));
    candidates.push(`${direct}.html`);
  }
  return candidates;
}
function findTarget(urlPath) {
  for (const candidate of candidateFiles(urlPath)) {
    if (fs.existsSync(candidate) && fs.statSync(candidate).isFile()) return candidate;
  }
  return null;
}

const htmlFiles = walk(distRoot).filter((file) => file.endsWith('.html'));
const htmlCache = new Map();
function getHtmlInfo(file) {
  if (htmlCache.has(file)) return htmlCache.get(file);
  const html = stripNonMarkup(fs.readFileSync(file, 'utf8'));
  const ids = new Set();
  for (const match of html.matchAll(/\bid=["']([^"']+)["']/g)) ids.add(decodeEntities(match[1]));
  const info = { html, ids };
  htmlCache.set(file, info);
  return info;
}

const errors = [];
const warnings = [];
let linkCount = 0;
let checkedInternal = 0;

for (const file of htmlFiles) {
  const { html } = getHtmlInfo(file);
  const relFile = path.relative(distRoot, file);
  for (const match of html.matchAll(/\b(?:href|src)=["']([^"']+)["']/gi)) {
    const raw = decodeEntities(match[1].trim());
    linkCount += 1;
    if (!raw || raw.startsWith('#') || raw.startsWith('//')) continue;
    if (/^(https?:|mailto:|tel:|data:|javascript:|blob:)/i.test(raw)) continue;
    if (raw.includes('{') || raw.includes('}') || raw.includes('undefined')) continue;
    const hashIndex = raw.indexOf('#');
    const hash = hashIndex >= 0 ? raw.slice(hashIndex + 1) : '';
    let pathPart = hashIndex >= 0 ? raw.slice(0, hashIndex) : raw;
    pathPart = pathPart.split('?')[0];
    if (!pathPart) continue;

    let targetFile;
    let targetPath;
    let isSamePage = false;
    if (pathPart.startsWith('/')) {
      targetPath = pathPart;
      if (base !== '/' && pathPart.startsWith(base)) targetPath = `/${pathPart.slice(base.length)}`;
      else if (base !== '/' && !pathPart.startsWith(base)) {
        errors.push(`${relFile}: root-relative link does not use site base ${base}: ${raw}`);
        continue;
      }
      targetFile = findTarget(targetPath);
      if (!targetFile) {
        errors.push(`${relFile}: missing target for ${raw}`);
        continue;
      }
    } else {
      const resolved = path.resolve(path.dirname(file), pathPart);
      const rel = path.relative(distRoot, resolved);
      if (rel.startsWith('..')) {
        errors.push(`${relFile}: link escapes dist: ${raw}`);
        continue;
      }
      targetPath = `/${rel.split(path.sep).join('/')}`;
      targetFile = findTarget(targetPath);
      if (!targetFile) {
        errors.push(`${relFile}: missing target for ${raw}`);
        continue;
      }
    }
    checkedInternal += 1;
    if (hash && targetFile.endsWith('.html')) {
      let anchor = hash;
      try { anchor = decodeURIComponent(hash); } catch {}
      const info = getHtmlInfo(targetFile);
      if (!info.ids.has(anchor)) {
        errors.push(`${relFile}: missing anchor #${anchor} in ${path.relative(distRoot, targetFile)} (from ${raw})`);
      }
    }
  }
}

if (errors.length) {
  console.error(`Link check failed: ${errors.length} problem(s) across ${htmlFiles.length} HTML files.`);
  for (const error of errors.slice(0, 80)) console.error(`  - ${error}`);
  if (errors.length > 80) console.error(`  ... and ${errors.length - 80} more`);
  process.exit(1);
}
for (const warning of warnings.slice(0, 20)) console.warn(`warning: ${warning}`);
console.log(`Link check passed: ${checkedInternal} internal links checked across ${htmlFiles.length} HTML files.`);
