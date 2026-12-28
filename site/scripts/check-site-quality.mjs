import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const distRoot = path.resolve(__dirname, '../dist');

function walk(dir) {
  const out = [];
  for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
    const abs = path.join(dir, entry.name);
    if (entry.isDirectory()) out.push(...walk(abs));
    else if (entry.name.endsWith('.html')) out.push(abs);
  }
  return out;
}

function stripBetween(html, startToken, endToken) {
  let out = '';
  let cursor = 0;
  while (cursor < html.length) {
    const start = html.indexOf(startToken, cursor);
    if (start === -1) {
      out += html.slice(cursor);
      break;
    }
    out += html.slice(cursor, start);
    const end = html.indexOf(endToken, start + startToken.length);
    if (end === -1) break;
    cursor = end + endToken.length;
  }
  return out;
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
  return stripTagBlock(stripTagBlock(stripBetween(html, '<!--', '-->'), 'script'), 'style');
}

const errors = [];
let pages = 0;
for (const file of walk(distRoot)) {
  // Google Search Console HTML-file verification is plain text, not a page.
  if (/^google[0-9a-f]+\.html$/i.test(path.basename(file))) continue;
  pages += 1;
  const rel = path.relative(distRoot, file);
  const html = stripNonMarkup(fs.readFileSync(file, 'utf8'));

  const headings = [...html.matchAll(/<h([1-6])\b/g)].map((m) => Number(m[1]));
  if (headings.length && headings[0] !== 1) errors.push(`${rel}: first heading is H${headings[0]}, expected H1`);
  if (headings.filter((h) => h === 1).length !== 1) errors.push(`${rel}: expected exactly one H1, found ${headings.filter((h) => h === 1).length}`);
  for (let i = 1; i < headings.length; i += 1) {
    if (headings[i] > headings[i - 1] + 1) {
      errors.push(`${rel}: skipped heading level H${headings[i - 1]} -> H${headings[i]}`);
      break;
    }
  }

  for (const match of html.matchAll(/<img\b[^>]*>/gi)) {
    if (!/\salt\s*=\s*(?:"[^"]*"|'[^']*')/i.test(match[0])) errors.push(`${rel}: <img> missing alt attribute`);
  }

  for (const match of html.matchAll(/<(a|button)\b([^>]*)>([\s\S]*?)<\/\1>/gi)) {
    const [, tag, attrs, inner] = match;
    const text = inner.replace(/<[^<>]*>/g, ' ').replace(/\s+/g, ' ').trim();
    if (!text && !/\s(?:aria-label|title|aria-labelledby)\s*=/i.test(attrs)) {
      errors.push(`${rel}: <${tag}> without accessible name`);
    }
  }

  const labels = [...html.matchAll(/<label\b[^>]*\bfor\s*=\s*["']([^"']+)["']/gi)].map((m) => m[1]);
  for (const match of html.matchAll(/<(input|select|textarea)\b([^>]*)>/gi)) {
    const [, tag, attrs] = match;
    if (/\s(?:aria-label|aria-labelledby|title)\s*=/i.test(attrs)) continue;
    const preceding = html.slice(0, match.index);
    const openLabels = (preceding.match(/<label\b/gi) || []).length;
    const closedLabels = (preceding.match(/<\/label>/gi) || []).length;
    const id = attrs.match(/\sid\s*=\s*["']([^"']+)["']/i)?.[1];
    if (!id || !labels.includes(id)) {
      if (openLabels <= closedLabels) errors.push(`${rel}: <${tag}> without label`);
    }
  }
}

if (errors.length) {
  console.error(`Site quality check failed: ${errors.length} problem(s) across ${pages} HTML files.`);
  for (const error of errors.slice(0, 40)) console.error(`  - ${error}`);
  if (errors.length > 40) console.error(`  ... and ${errors.length - 40} more`);
  process.exit(1);
}
console.log(`Site quality check passed: ${pages} HTML files (heading order, image alt, accessible names, form labels).`);
