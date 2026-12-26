import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { parse as parseYaml } from 'yaml';
import GithubSlugger from 'github-slugger';

const __dirname = path.dirname(fileURLToPath(import.meta.url));
const siteRoot = path.resolve(__dirname, '..');
const repoRoot = path.resolve(siteRoot, '..');
const docsRoot = path.join(repoRoot, 'docs');
const contentRoot = path.join(siteRoot, 'src/content/docs');
const generatedRoot = path.join(siteRoot, 'src/generated');
const publicRoot = path.join(siteRoot, 'public');
const rawRoot = path.join(publicRoot, 'raw/docs');
const assetsRoot = path.join(publicRoot, 'docs-assets');

const REPO_URL = 'https://github.com/RohithV16/aem-job-manager';
const BLOB_BASE = `${REPO_URL}/blob/main`;
const EDIT_BASE = `${REPO_URL}/edit/main`;
const SITE_BASE = normalizeBase(process.env.SITE_BASE || '/');

const CATEGORY_ORDER = ['Start here', 'Configuration and operations', 'Architecture and security', 'Reference', 'Contributing'];
const CATEGORY_SLUGS = {
  'Start here': 'start-here',
  'Configuration and operations': 'configuration-and-operations',
  'Architecture and security': 'architecture-and-security',
  Reference: 'reference',
  Contributing: 'contributing',
};
const LANDING_GROUPS = [
  { id: 'inspect', label: 'Inspect', blurb: 'See what is running and why it is stuck.' },
  { id: 'safety', label: 'Act safely', blurb: 'Gated writes, scoped roles, and a read-only default.' },
  { id: 'prove', label: 'Prove what happened', blurb: 'Write-ahead audit and actionable failure notifications.' },
];

function normalizeBase(value) {
  let base = String(value || '/').trim();
  if (!base.startsWith('/')) base = '/' + base;
  if (!base.endsWith('/')) base += '/';
  return base;
}
function trimSlashes(value) {
  let start = 0;
  let end = value.length;
  while (start < end && value[start] === '/') start += 1;
  while (end > start && value[end - 1] === '/') end -= 1;
  return value.slice(start, end);
}
function trimTrailingSlashes(value) {
  let end = value.length;
  while (end > 0 && value[end - 1] === '/') end -= 1;
  return value.slice(0, end);
}
function headingInfo(line) {
  let level = 0;
  while (level < line.length && line[level] === '#') level += 1;
  if (level < 1 || level > 6) return null;
  const separator = line[level];
  if (separator !== ' ' && separator !== '\t') return null;
  const title = line.slice(level).trim();
  return title ? { level, title } : null;
}
function atxTitle(line, level) {
  const info = headingInfo(line);
  return info && info.level === level ? info.title : null;
}
const withBase = (p) => (p === '/' ? SITE_BASE : SITE_BASE + p.replace(/^\//, ''));
const docUrl = (route) => withBase(`docs/${trimSlashes(route)}/`);
const rawUrl = (route) => withBase(`raw/docs/${trimSlashes(route)}.md`);
const assetUrl = (repoRel) => withBase(`docs-assets/${repoRel.replace(/^docs\//, '')}`);

function escapeHtml(value) {
  return String(value)
    .replaceAll('&', '&amp;')
    .replaceAll('<', '&lt;')
    .replaceAll('>', '&gt;')
    .replaceAll('"', '&quot;');
}
function resetDir(dir) {
  fs.rmSync(dir, { recursive: true, force: true });
  fs.mkdirSync(dir, { recursive: true });
}
function copyDir(src, dest) {
  if (!fs.existsSync(src)) return;
  fs.mkdirSync(dest, { recursive: true });
  for (const entry of fs.readdirSync(src, { withFileTypes: true })) {
    const from = path.join(src, entry.name);
    const to = path.join(dest, entry.name);
    if (entry.isDirectory()) copyDir(from, to);
    else if (entry.name !== 'README.md') fs.copyFileSync(from, to);
  }
}
function parseFrontmatter(text, source) {
  const normalized = text.replace(/\r\n/g, '\n');
  if (!normalized.startsWith('---\n')) throw new Error(`Missing frontmatter: ${source}`);
  const end = normalized.indexOf('\n---\n', 4);
  if (end === -1) throw new Error(`Unclosed frontmatter: ${source}`);
  const raw = normalized.slice(4, end);
  const data = parseYaml(raw) ?? {};
  const body = normalized.slice(end + 5);
  return { data, body };
}
function stripLeadingH1(body, title, source) {
  const lines = body.split('\n');
  let i = 0;
  while (i < lines.length && lines[i].trim() === '') i++;
  if (!lines[i] || !lines[i].startsWith('# ')) throw new Error(`Expected a leading H1 in ${source}`);
  const h1 = lines[i].replace(/^#\s+/, '').trim();
  if (h1 !== title) throw new Error(`H1/title mismatch in ${source}: H1 ${JSON.stringify(h1)} != frontmatter ${JSON.stringify(title)}`);
  i++;
  while (i < lines.length && lines[i].trim() === '') i++;
  return lines.slice(i).join('\n');
}
function frontmatter(fields) {
  const lines = ['---'];
  for (const [key, value] of Object.entries(fields)) {
    if (value === undefined) continue;
    if (typeof value === 'boolean' || typeof value === 'number') lines.push(`${key}: ${value}`);
    else if (typeof value === 'object') {
      lines.push(`${key}:`);
      for (const [k, v] of Object.entries(value)) lines.push(`  ${k}: ${typeof v === 'number' ? v : JSON.stringify(v)}`);
    } else lines.push(`${key}: ${JSON.stringify(value)}`);
  }
  lines.push('---', '');
  return lines.join('\n');
}
function slugFor(text) {
  return new GithubSlugger().slug(text);
}
function walkMd(dir, prefix = '') {
  const out = [];
  for (const entry of fs.readdirSync(dir, { withFileTypes: true }).sort((a, b) => a.name.localeCompare(b.name))) {
    const rel = prefix ? `${prefix}/${entry.name}` : entry.name;
    const abs = path.join(dir, entry.name);
    if (entry.isDirectory()) {
      if (rel === 'release-drills' || rel === 'website-assets') continue;
      out.push(...walkMd(abs, rel));
    } else if (entry.name.endsWith('.md') && rel !== 'README.md') out.push(rel);
  }
  return out;
}
function routeIdForSource(rel) {
  if (rel === 'dispatcher/README.md') return 'operations/dispatcher';
  return rel.replace(/\.md$/, '');
}
function isExcludedDoc(rel) {
  return rel === 'README.md' || rel.startsWith('release-drills/') || rel.startsWith('website-assets/');
}

//
// Clean generated output directories and copy static docs assets.
//
const diagramAssets = JSON.parse(fs.readFileSync(path.join(siteRoot, 'src/data/diagram-assets.json'), 'utf8'));
resetDir(contentRoot);
resetDir(generatedRoot);
resetDir(rawRoot);
resetDir(assetsRoot);
fs.mkdirSync(path.join(assetsRoot, 'diagrams'), { recursive: true });
for (const meta of Object.values(diagramAssets)) {
  fs.copyFileSync(path.join(siteRoot, 'src/assets/diagrams', meta.file), path.join(assetsRoot, 'diagrams', meta.file));
}
fs.mkdirSync(path.join(assetsRoot, 'dispatcher'), { recursive: true });
fs.copyFileSync(path.join(docsRoot, 'dispatcher/ajm_filters.any'), path.join(assetsRoot, 'dispatcher/ajm_filters.any'));
copyDir(path.join(docsRoot, 'website-assets/console'), path.join(assetsRoot, 'website-assets/console'));
fs.mkdirSync(path.join(siteRoot, 'src/assets'), { recursive: true });
fs.copyFileSync(path.join(docsRoot, 'website-assets/brand/icon.svg'), path.join(siteRoot, 'src/assets/icon.svg'));
fs.mkdirSync(publicRoot, { recursive: true });
fs.copyFileSync(path.join(docsRoot, 'website-assets/brand/icon.svg'), path.join(publicRoot, 'favicon.svg'));
fs.copyFileSync(path.join(docsRoot, 'website-assets/brand/banner@2x.png'), path.join(publicRoot, 'og-banner.png'));

//
// Configuration index parsed from the canonical configuration guide.
//
const configSourceRel = 'getting-started/configuration.md';
const configRaw = fs.readFileSync(path.join(docsRoot, configSourceRel), 'utf8');
const configFm = parseFrontmatter(configRaw, configSourceRel);
const configBody = stripLeadingH1(configFm.body, configFm.data.title, configSourceRel);

const JAVA_TYPE_TOKENS = new Set([
  'Boolean', 'Byte', 'Character', 'Double', 'Float', 'Integer', 'Long', 'Short', 'String', 'Object',
  'Boolean[]', 'Integer[]', 'Long[]', 'String[]',
]);

function parseConfigIndex(body) {
  const slugs = new GithubSlugger();
  const keys = [];
  let section = '';
  let sectionSlug = '';
  let inFence = false;
  for (const line of body.split('\n')) {
    const fence = line.match(/^\s*(```+|~~~+)/);
    if (fence) { inFence = !inFence; continue; }
    if (inFence) continue;
    const h2 = atxTitle(line, 2);
    if (h2 !== null) {
      section = h2;
      sectionSlug = slugs.slug(section);
      continue;
    }
    if (!section || /fixed defaults|^related$/i.test(section)) continue;
    // Four-column tables: Key | Type | Default | What it does
    const trimmedLine = line.trimEnd();
    if (!trimmedLine.startsWith('|') || !trimmedLine.endsWith('|')) continue;
    const cells = trimmedLine.split('|');
    if (cells.length < 6) continue;
    const keyCell = cells[1].trim();
    if (!keyCell.startsWith('`') || !keyCell.endsWith('`')) continue;
    const key = keyCell.slice(1, -1);
    if (!/^[A-Za-z][A-Za-z0-9]*$/.test(key)) continue;
    const rawType = cells[2].trim();
    const rawDefault = cells[3].trim();
    const description = cells.slice(4, -1).join('|').trim();
    const type = rawType.replace(/^`|`$/g, '').trim();
    const defaultValue = rawDefault.replace(/^`|`$/g, '').trim();
    if (!type || !defaultValue || !description) {
      throw new Error(`Incomplete 4-column config row for ${key} in ${section}`);
    }
    if (JAVA_TYPE_TOKENS.has(defaultValue)) {
      throw new Error(`Generated default for ${key} looks like a Java type token: ${defaultValue}`);
    }
    keys.push({
      key,
      type,
      default: defaultValue,
      description,
      section,
      sectionSlug,
      anchor: `key-${key}`,
      url: `${docUrl('getting-started/configuration')}#key-${key}`,
    });
  }
  return keys;
}
const configIndex = parseConfigIndex(configBody);
const configByKey = new Map(configIndex.map((entry) => [entry.key, entry]));
if (configByKey.size !== configIndex.length) throw new Error('Duplicate configuration key parsed');
if (configIndex.length === 0) throw new Error('No OSGi keys parsed from configuration.md');
for (const entry of configIndex) {
  if (JAVA_TYPE_TOKENS.has(entry.default)) throw new Error(`Invalid generated default for ${entry.key}: ${entry.default}`);
}
if (configByKey.get('readOnlyMode')?.default !== 'true' || configByKey.get('viewerGroups')?.default !== '[]') {
  throw new Error('Generated configuration defaults failed the readOnlyMode/viewerGroups sanity check');
}

function renderConfigBody(body) {
  const lines = body.split('\n');
  const out = [];
  let section = '';
  let inFence = false;
  for (const line of lines) {
    const fence = line.match(/^\s*(```+|~~~+)/);
    if (fence) { inFence = !inFence; out.push(line); continue; }
    if (!inFence) {
      const h2 = atxTitle(line, 2);
      if (h2 !== null) section = h2;
    }
    if (!inFence && section && !/fixed defaults|^related$/i.test(section)) {
      const row = line.match(/^\|\s*`([A-Za-z][A-Za-z0-9]*)`\s*\|(.*)$/);
      if (row && configByKey.has(row[1])) {
        const key = row[1];
        out.push(`| <code id="key-${key}" class="config-key" data-pagefind-weight="2" data-pagefind-meta="config-key">${key}</code> |${row[2]}`);
        continue;
      }
    }
    out.push(line);
  }
  let rendered = out.join('\n');
  const toolbar = `<div class="config-lookup" role="search" aria-label="Filter OSGi configuration keys">
  <div class="config-lookup-label"><span class="mono">OSGi configuration index</span><span class="config-lookup-count" data-config-count aria-live="polite">${configIndex.length} keys</span></div>
  <div class="config-lookup-field">
    <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><circle cx="11" cy="11" r="7"/><path d="m20 20-3.5-3.5"/></svg>
    <input id="config-key-filter" type="search" aria-label="Filter OSGi configuration keys" placeholder="Filter by key, default, or description — try readOnlyMode" autocomplete="off" spellcheck="false" data-config-filter>
    <button type="button" class="config-lookup-clear" data-config-reset hidden>Clear</button>
  </div>
  <p class="config-lookup-hint">Keys link directly from API endpoint pages and the write-gate matrix. Filtering only hides rows; the table stays complete.</p>
</div>`;
  rendered = rendered.replace('## Groups (start here)', `${toolbar}\n\n## Groups (start here)`);
  return rendered;
}

//
// API manifest validation and section parsing.
//
const apiManifest = JSON.parse(fs.readFileSync(path.join(siteRoot, 'src/data/api-pages.json'), 'utf8'));
const apiGroupById = new Map(apiManifest.groups.map((g) => [g.id, g]));
for (const page of apiManifest.pages) {
  if (!apiGroupById.has(page.group)) throw new Error(`API manifest: unknown group ${page.group} on ${page.slug}`);
  for (const key of page.relatedConfigKeys || []) {
    if (!configByKey.has(key)) throw new Error(`API manifest: relatedConfigKeys ${JSON.stringify(key)} on ${page.slug} is not in configuration.md`);
  }
}
const apiSourceRel = 'reference/api.md';
const apiRaw = fs.readFileSync(path.join(docsRoot, apiSourceRel), 'utf8');
const apiFm = parseFrontmatter(apiRaw, apiSourceRel);
const apiBody = stripLeadingH1(apiFm.body, apiFm.data.title, apiSourceRel);

function splitH2(body) {
  const lines = body.split('\n');
  const intro = [];
  const sections = [];
  let current = null;
  let inFence = false;
  for (const line of lines) {
    if (/^\s*(```+|~~~+)/.test(line)) inFence = !inFence;
    const h2 = !inFence ? atxTitle(line, 2) : null;
    if (h2 !== null) {
      if (current) sections.push({ heading: current.heading, lines: current.lines });
      current = { heading: h2, lines: [] };
    } else if (current) current.lines.push(line);
    else intro.push(line);
  }
  if (current) sections.push({ heading: current.heading, lines: current.lines });
  return {
    intro: intro.join('\n').trim(),
    sections: sections.map((s) => ({ heading: s.heading, body: s.lines.join('\n').trim() })),
  };
}
const apiParts = splitH2(apiBody);
const apiSectionByHeading = new Map(apiParts.sections.map((s) => [s.heading, s.body]));
const manifestByHeading = new Map();
for (const page of apiManifest.pages) {
  if (manifestByHeading.has(page.sourceHeading)) throw new Error(`API manifest duplicate sourceHeading: ${page.sourceHeading}`);
  manifestByHeading.set(page.sourceHeading, page);
}
for (const section of apiParts.sections) {
  if (!manifestByHeading.has(section.heading)) throw new Error(`API manifest missing sourceHeading: ${section.heading}`);
}
for (const page of apiManifest.pages) {
  if (!apiSectionByHeading.has(page.sourceHeading)) throw new Error(`API manifest sourceHeading not found in api.md: ${page.sourceHeading}`);
}
const apiSlugs = new Set();
for (const page of apiManifest.pages) {
  if (apiSlugs.has(page.slug)) throw new Error(`API manifest duplicate slug: ${page.slug}`);
  apiSlugs.add(page.slug);
}
const apiH2AnchorToSlug = new Map();
const apiSubAnchorToSlug = new Map();
for (const section of apiParts.sections) {
  const page = manifestByHeading.get(section.heading);
  apiH2AnchorToSlug.set(slugFor(section.heading), page.slug);
  const subSlugger = new GithubSlugger();
  let inFence = false;
  for (const line of section.body.split('\n')) {
    if (/^\s*(```+|~~~+)/.test(line)) { inFence = !inFence; continue; }
    if (inFence) continue;
    const info = headingInfo(line);
    if (info && info.level >= 3 && info.level <= 6 && !apiSubAnchorToSlug.has(subSlugger.slug(info.title))) {
      apiSubAnchorToSlug.set(subSlugger.slug(info.title), page.slug);
    }
  }
}
function resolveApiAnchor(anchor) {
  if (!anchor) return docUrl('reference/api');
  if (apiH2AnchorToSlug.has(anchor)) return docUrl(`reference/api/${apiH2AnchorToSlug.get(anchor)}`);
  if (apiSubAnchorToSlug.has(anchor)) return `${docUrl(`reference/api/${apiSubAnchorToSlug.get(anchor)}`)}#${anchor}`;
  return `${docUrl('reference/api')}#${anchor}`;
}

//
// Markdown link/image rewriting.
//
const IMAGE_EXT = /\.(png|jpe?g|gif|webp|svg|avif)$/i;
function rewriteTarget(target, sourceRel, isImage) {
  if (!target) return target;
  if (/^(https?:|mailto:|tel:|data:)/i.test(target) || target.startsWith('//')) return target;
  if (target.startsWith('/')) return target;
  const apiSource = sourceRel === apiSourceRel;
  if (target.startsWith('#')) {
    if (apiSource) return resolveApiAnchor(target.slice(1));
    return target;
  }
  const hashIndex = target.indexOf('#');
  const queryIndex = target.indexOf('?');
  let splitIndex = -1;
  if (hashIndex >= 0 && queryIndex >= 0) splitIndex = Math.min(hashIndex, queryIndex);
  else splitIndex = Math.max(hashIndex, queryIndex);
  let pathPart = splitIndex >= 0 ? target.slice(0, splitIndex) : target;
  const suffix = splitIndex >= 0 ? target.slice(splitIndex) : '';
  const anchor = hashIndex >= 0 ? target.slice(hashIndex + 1) : '';
  pathPart = pathPart.replace(/^<|>$/g, '');
  const repoRel = path.posix.normalize(path.posix.join('docs', path.posix.dirname(sourceRel), pathPart));
  const ext = path.posix.extname(repoRel).toLowerCase();
  const wantImage = isImage || IMAGE_EXT.test(repoRel);

  if (wantImage) {
    if (repoRel.startsWith('docs/diagrams/')) {
      const base = path.posix.basename(repoRel).replace(/\.(png|svg|jpe?g|webp)$/i, '');
      const meta = diagramAssets[base];
      if (meta) return withBase(`docs-assets/diagrams/${meta.file}`);
    }
    return assetUrl(repoRel);
  }
  if (ext === '.drawio') return `${BLOB_BASE}/${repoRel}`;
  if (ext && ext !== '.md' && ext !== '.html') {
    if (fs.existsSync(path.join(repoRoot, repoRel))) return assetUrl(repoRel);
    return target;
  }
  if (repoRel === 'docs/README.md') return withBase('docs/') + (anchor ? `#${anchor}` : '');
  if (repoRel.startsWith('docs/')) {
    const relDocs = repoRel.slice('docs/'.length);
    if (relDocs === 'reference/api.md') return resolveApiAnchor(anchor);
    if (isExcludedDoc(relDocs)) {
      if (fs.existsSync(path.join(repoRoot, repoRel))) return `${BLOB_BASE}/${repoRel}${anchor ? `#${anchor}` : ''}`;
      return target;
    }
    const route = routeIdForSource(relDocs);
    return docUrl(route) + (anchor ? `#${anchor}` : '');
  }
  if (repoRel === 'CHANGELOG.md') return docUrl('changelog') + (anchor ? `#${anchor}` : '');
  if (fs.existsSync(path.join(repoRoot, repoRel))) return `${BLOB_BASE}/${repoRel}${anchor ? `#${anchor}` : ''}`;
  return target;
}
function rewriteInline(text, sourceRel) {
  const codeSpans = [];
  const protectedText = text.replace(/`[^`\n]+`/g, (match) => {
    codeSpans.push(match);
    return `\uE000${codeSpans.length - 1}\uE000`;
  });
  let rewritten = '';
  let index = 0;
  while (index < protectedText.length) {
    const image = protectedText[index] === '!';
    const open = image ? index + 1 : index;
    if (protectedText[open] !== '[') {
      rewritten += protectedText[index];
      index += 1;
      continue;
    }
    const closeBracket = protectedText.indexOf(']', open + 1);
    const lineEnd = protectedText.indexOf('\n', open + 1);
    if (closeBracket === -1 || (lineEnd !== -1 && closeBracket > lineEnd) || protectedText[closeBracket + 1] !== '(') {
      rewritten += protectedText[index];
      index += 1;
      continue;
    }
    const targetStart = closeBracket + 2;
    let targetEnd = targetStart;
    while (targetEnd < protectedText.length) {
      const ch = protectedText[targetEnd];
      if (ch === ')' || ch === ' ' || ch === '\t' || ch === '\r' || ch === '\n') break;
      targetEnd += 1;
    }
    if (targetEnd === targetStart || targetEnd >= protectedText.length) {
      rewritten += protectedText[index];
      index += 1;
      continue;
    }
    let end = -1;
    let title = '';
    if (protectedText[targetEnd] === ')') {
      end = targetEnd + 1;
    } else {
      let quoteStart = targetEnd;
      while (quoteStart < protectedText.length && (protectedText[quoteStart] === ' ' || protectedText[quoteStart] === '\t' || protectedText[quoteStart] === '\r' || protectedText[quoteStart] === '\n')) quoteStart += 1;
      if (quoteStart > targetEnd && protectedText[quoteStart] === '"') {
        const quoteEnd = protectedText.indexOf('"', quoteStart + 1);
        if (quoteEnd !== -1 && protectedText[quoteEnd + 1] === ')') {
          title = protectedText.slice(targetEnd, quoteEnd + 1);
          end = quoteEnd + 2;
        }
      }
    }
    if (end === -1) {
      rewritten += protectedText[index];
      index += 1;
      continue;
    }
    const pre = protectedText.slice(index, targetStart);
    const target = protectedText.slice(targetStart, targetEnd);
    rewritten += `${pre}${rewriteTarget(target, sourceRel, image)}${title})`;
    index = end;
  }
  const rewrittenHtml = rewritten.replace(/<(?:img|video|source|audio)\b[^>]*>/gi, (tag) =>
    tag.replace(
      /(\s(?:src|poster)=["'])([^"']+)(["'])/gi,
      (match, before, target, after) => `${before}${rewriteTarget(target, sourceRel, true)}${after}`,
    ),
  );
  return rewrittenHtml.replace(/\uE000(\d+)\uE000/g, (_, index) => codeSpans[Number(index)]);
}
function rewriteMarkdown(md, sourceRel) {
  const lines = md.split('\n');
  const out = [];
  let buffer = [];
  let inFence = false;
  let fenceChar = '';
  const flush = () => {
    if (!buffer.length) return;
    out.push(rewriteInline(buffer.join('\n'), sourceRel));
    buffer = [];
  };
  for (const line of lines) {
    const fence = line.match(/^\s*(```+|~~~+)/);
    if (!inFence && fence) {
      flush();
      inFence = true;
      fenceChar = fence[1][0];
      out.push(line);
    } else if (inFence) {
      out.push(line);
      if (fence && fence[1][0] === fenceChar) inFence = false;
    } else buffer.push(line);
  }
  flush();
  return out.join('\n');
}
function upgradeImagesForHtml(md) {
  return md.replace(/!\[([^\]]*)\]\(([^)\s]+)(?:\s+"[^"]*")?\)/g, (match, alt, url) => {
    const file = url.split('/').pop();
    const meta = Object.values(diagramAssets).find((item) => item.file === file);
    if (!meta) return match;
    const safeAlt = alt.replaceAll('"', '&quot;');
    return `<img src="${url}" alt="${safeAlt}" width="${meta.width}" height="${meta.height}" loading="lazy" decoding="async">`;
  });
}
function normalizeEndpointHeadings(md) {
  const lines = md.split('\n');
  let inFence = false;
  let firstLevel = null;
  for (const line of lines) {
    if (/^\s*(```+|~~~+)/.test(line)) { inFence = !inFence; continue; }
    if (inFence) continue;
    const heading = line.match(/^(#{1,6})\s+/);
    if (heading) { firstLevel = heading[1].length; break; }
  }
  if (firstLevel === null || firstLevel <= 2) return md;
  const shift = firstLevel - 2;
  inFence = false;
  return lines.map((line) => {
    if (/^\s*(```+|~~~+)/.test(line)) { inFence = !inFence; return line; }
    if (inFence) return line;
    const info = headingInfo(line);
    if (!info) return line;
    if (info.level < firstLevel) return line;
    const rest = line.slice(info.level);
    return `${'#'.repeat(Math.max(2, info.level - shift))}${rest}`;
  }).join('\n');
}

//
// API endpoint pages + API overview.
//
const endpointMeta = [];
const rawPages = new Map();
const apiEntries = [];
function methodBadge(method) {
  const m = method.toLowerCase();
  return `<span class="api-method api-method--${m}">${escapeHtml(method)}</span>`;
}
function buildEndpointMetaHtml(page) {
  const methods = page.methods.length
    ? page.methods.map(methodBadge).join('')
    : '<span class="api-kind">Convention</span>';
  const paths = page.paths.length
    ? page.paths.map((p) => `<code>${escapeHtml(p)}</code>`).join('')
    : '';
  const formats = page.formats.length
    ? page.formats.map((f) => `<span class="api-format">${escapeHtml(f)}</span>`).join('')
    : '';
  return `<div class="api-endpoint-meta" data-pagefind-weight="1.8" data-pagefind-meta="type:api-endpoint">\n  <div class="api-endpoint-row">${methods}${paths ? `<div class="api-endpoint-paths">${paths}</div>` : ''}</div>\n  ${formats ? `<div class="api-endpoint-formats">${formats}</div>` : ''}\n</div>`;
}
function relatedConfigMarkdown(keys) {
  if (!keys?.length) return '';
  const lines = keys.map((key) => {
    const info = configByKey.get(key);
    return `- [\`${key}\`](${info.url}) — default: ${info.default} · ${info.section}`;
  });
  return `\n\n## Related configuration\n\n${lines.join('\n')}\n`;
}
for (const page of apiManifest.pages) {
  const sourceBody = apiSectionByHeading.get(page.sourceHeading);
  const rewritten = normalizeEndpointHeadings(rewriteMarkdown(sourceBody, apiSourceRel).trim());
  const related = relatedConfigMarkdown(page.relatedConfigKeys || []);
  const route = `reference/api/${page.slug}`;
  const contentPath = path.join(contentRoot, 'docs', `${route}.md`);
  fs.mkdirSync(path.dirname(contentPath), { recursive: true });
  const htmlHeader = buildEndpointMetaHtml(page);
  const body = `${htmlHeader}\n\n${upgradeImagesForHtml(rewritten)}${related}`;
  fs.writeFileSync(contentPath, frontmatter({ title: page.title, description: page.summary || apiFm.data.description }) + body);
  const rawBody = `# ${page.title}\n\n${page.methods.length ? `**${page.methods.join(' / ')}** · ` : ''}${page.paths.map((p) => `\`${p}\``).join(' · ')}${page.formats.length ? ` · ${page.formats.join(' / ')}` : ''}\n\n${rewritten}${related}\n`;
  rawPages.set(route, rawBody);
  fs.mkdirSync(path.dirname(path.join(rawRoot, `${route}.md`)), { recursive: true });
  fs.writeFileSync(path.join(rawRoot, `${route}.md`), rawBody);
  const entry = {
    id: `docs/${route}`,
    route,
    url: docUrl(route),
    rawUrl: rawUrl(route),
    title: page.title,
    description: page.summary || '',
    category: 'HTTP API',
    categorySlug: 'reference',
    order: page.order,
    kind: 'api',
    sourcePath: 'docs/reference/api.md',
    editUrl: `${EDIT_BASE}/docs/reference/api.md`,
    api: {
      methods: page.methods,
      paths: page.paths,
      formats: page.formats,
      group: page.group,
      groupLabel: apiGroupById.get(page.group).label,
      summary: page.summary || '',
    },
  };
  apiEntries.push(entry);
}
endpointMeta.push(...apiEntries);

const apiGroupsSorted = [...apiManifest.groups].sort((a, b) => a.order - b.order);
const apiFilterChips = [
  { id: 'all', label: 'All' },
  { id: 'reads', label: 'Reads' },
  { id: 'writes', label: 'Writes' },
  { id: 'other', label: 'Exports & more' },
];
const apiFilterBar = `<div class="api-filter-bar" role="group" aria-label="Filter endpoints by kind" data-pagefind-ignore>
${apiFilterChips.map((chip, i) => `<button type="button" class="api-filter-chip" data-api-filter="${chip.id}" aria-pressed="${i === 0}">${chip.label}</button>`).join('\n')}
</div>
<p class="api-filter-status mono" data-api-filter-status aria-live="polite" data-pagefind-ignore>Showing ${apiEntries.length} of ${apiEntries.length} endpoints.</p>`;
const apiCardsHtml = apiGroupsSorted.map((group) => {
  const entries = apiEntries.filter((e) => e.api.group === group.id).sort((a, b) => a.order - b.order);
  const cards = entries.map((e) => `<a class="api-card" href="${e.url}" data-api-group="${group.id}" data-api-methods="${escapeHtml(e.api.methods.join(' '))}">
  <span class="api-card-top"><span class="api-card-methods">${e.api.methods.length ? e.api.methods.map(methodBadge).join('') : '<span class="api-kind">Convention</span>'}</span><span class="api-card-arrow" aria-hidden="true">→</span></span>
  <strong>${escapeHtml(e.title)}</strong>
  <span class="api-card-path">${e.api.paths.map((p) => `<code>${escapeHtml(p)}</code>`).join(' ')}</span>
  <span class="api-card-summary">${escapeHtml(e.description)}</span>
</a>`).join('\n');
  return `<section class="api-group" data-api-group="${group.id}">\n\n## ${group.label}\n\n<div class="api-cards">\n${cards}\n</div>\n\n</section>`;
}).join('\n\n');
const apiIntroRewritten = rewriteMarkdown(apiParts.intro, apiSourceRel).trim();
const apiOverviewHtml = `${apiIntroRewritten}\n\n## Browse endpoints\n\n<p class="api-browse-lede">Every endpoint lives under the dashboard API tree. Generated pages are split from the canonical <code>docs/reference/api.md</code> by the site build.</p>\n\n${apiFilterBar}\n\n${apiCardsHtml}\n`;
fs.mkdirSync(path.join(contentRoot, 'docs/reference'), { recursive: true });
fs.writeFileSync(path.join(contentRoot, 'docs/reference/api.md'), frontmatter({ title: apiFm.data.title, description: apiFm.data.description }) + apiOverviewHtml);
const apiOverviewRaw = `# HTTP API\n\n${apiIntroRewritten}\n\n## Endpoints\n\n${apiGroupsSorted.map((group) => {
  const entries = apiEntries.filter((e) => e.api.group === group.id).sort((a, b) => a.order - b.order);
  return `### ${group.label}\n\n${entries.map((e) => `- [${e.title}](${e.url})${e.api.paths.length ? ` — ${e.api.methods.join('/')} ${e.api.paths.join(' / ')}` : ''}: ${e.description}`).join('\n')}`;
}).join('\n\n')}\n`;
rawPages.set('reference/api', apiOverviewRaw);
fs.writeFileSync(path.join(rawRoot, 'reference/api.md'), apiOverviewRaw);
const apiOverviewEntry = {
  id: 'docs/reference/api',
  route: 'reference/api',
  url: docUrl('reference/api'),
  rawUrl: rawUrl('reference/api'),
  title: apiFm.data.title,
  description: apiFm.data.description,
  category: 'Reference',
  categorySlug: 'reference',
  order: 1,
  landing: apiFm.data.landing || [],
  kind: 'api',
  sourcePath: 'docs/reference/api.md',
  editUrl: `${EDIT_BASE}/docs/reference/api.md`,
};

//
// Normal documentation pages.
//
const normalEntries = [];
const sourceFiles = walkMd(docsRoot).filter((rel) => rel !== apiSourceRel);
for (const rel of sourceFiles) {
  const sourcePath = path.join(docsRoot, rel);
  const text = fs.readFileSync(sourcePath, 'utf8');
  const { data, body } = parseFrontmatter(text, `docs/${rel}`);
  for (const field of ['title', 'description', 'category', 'order']) {
    if (data[field] === undefined) throw new Error(`Missing frontmatter field ${field}: docs/${rel}`);
  }
  if (!CATEGORY_ORDER.includes(data.category)) throw new Error(`Unknown category ${data.category}: docs/${rel}`);
  if (data.landing && !Array.isArray(data.landing)) throw new Error(`landing must be a list: docs/${rel}`);
  const contentBody = stripLeadingH1(body, data.title, `docs/${rel}`);
  const rewritten = rewriteMarkdown(contentBody, rel).trim();
  const route = routeIdForSource(rel);
  const isConfig = rel === configSourceRel;
  const renderedBody = isConfig ? renderConfigBody(rewritten) : upgradeImagesForHtml(rewritten);
  const outPath = path.join(contentRoot, 'docs', `${route}.md`);
  fs.mkdirSync(path.dirname(outPath), { recursive: true });
  fs.writeFileSync(outPath, frontmatter({ title: data.title, description: data.description }) + renderedBody + '\n');
  const rawBody = `# ${data.title}\n\n${rewritten}\n`;
  rawPages.set(route, rawBody);
  fs.mkdirSync(path.dirname(path.join(rawRoot, `${route}.md`)), { recursive: true });
  fs.writeFileSync(path.join(rawRoot, `${route}.md`), rawBody);
  normalEntries.push({
    id: `docs/${route}`,
    route,
    url: docUrl(route),
    rawUrl: rawUrl(route),
    title: data.title,
    description: data.description,
    category: data.category,
    categorySlug: CATEGORY_SLUGS[data.category],
    order: Number(data.order),
    landing: data.landing || [],
    kind: 'doc',
    sourcePath: `docs/${rel}`,
    editUrl: `${EDIT_BASE}/docs/${rel}`,
  });
}
normalEntries.push(apiOverviewEntry);
normalEntries.sort((a, b) => {
  const c = CATEGORY_ORDER.indexOf(a.category) - CATEGORY_ORDER.indexOf(b.category);
  return c !== 0 ? c : a.order - b.order || a.title.localeCompare(b.title);
});

//
// Changelog split: current page + archive index + archive release pages.
//
const changelogRaw = fs.readFileSync(path.join(repoRoot, 'CHANGELOG.md'), 'utf8').replace(/\r\n/g, '\n');
const clLines = changelogRaw.split('\n');
let clIntroLines = [];
let clCurrent = null;
const clSections = [];
let clInFence = false;
for (const line of clLines) {
  if (/^\s*(```+|~~~+)/.test(line)) clInFence = !clInFence;
  if (!clInFence && /^#\s+/.test(line) && clSections.length === 0 && !clCurrent) continue;
  const h2 = !clInFence ? atxTitle(line, 2) : null;
  if (h2 !== null) {
    if (clCurrent) clSections.push({ heading: clCurrent.heading, lines: clCurrent.lines });
    clCurrent = { heading: h2, lines: [] };
  } else if (clCurrent) clCurrent.lines.push(line);
  else clIntroLines.push(line);
}
if (clCurrent) clSections.push({ heading: clCurrent.heading, lines: clCurrent.lines });
for (const section of clSections) {
  section.lines = rewriteMarkdown(section.lines.join('\n'), '../CHANGELOG.md').split('\n');
}
const changelogEntries = [];
const currentSections = [];
const archiveSections = [];
let latestReleaseTaken = false;
clSections.forEach((section, index) => {
  const isUnreleased = /^unreleased$/i.test(section.heading);
  if (isUnreleased) currentSections.push(section);
  else if (!latestReleaseTaken && !/unreleased/i.test(section.heading)) {
    latestReleaseTaken = true;
    currentSections.push(section);
  } else archiveSections.push(section);
});
const currentChangelogBody = currentSections.map((s) => `## ${s.heading}\n\n${s.lines.join('\n').trim()}`).join('\n\n');
const archiveLinkCard = `<div class="changelog-archive-link"><div><span class="mono">Older releases</span><p>Historical release notes are kept out of site search so current guidance stays easy to find.</p></div><a class="btn-ledger" href="${docUrl('changelog/archive')}">Open the changelog archive <span aria-hidden="true">→</span></a></div>`;
const changelogLead = `What changed in AEM Job Manager. The current release line and unreleased work are below; older notes live in the [changelog archive](${docUrl('changelog/archive')}).\n\n`;
const changelogContent = `${changelogLead}${currentChangelogBody}\n\n${archiveLinkCard}\n`;
const changelogId = 'docs/changelog';
fs.mkdirSync(path.join(contentRoot, 'docs'), { recursive: true });
fs.writeFileSync(path.join(contentRoot, 'docs/changelog.md'), frontmatter({ title: 'Changelog', description: 'What changed in AEM Job Manager: current release line and unreleased work.' }) + changelogContent);
const changelogRawPage = `# Changelog\n\n${changelogLead}${currentChangelogBody}\n`;
rawPages.set('changelog', changelogRawPage);
fs.writeFileSync(path.join(rawRoot, 'changelog.md'), changelogRawPage);
const changelogEntry = {
  id: changelogId,
  route: 'changelog',
  url: docUrl('changelog'),
  rawUrl: rawUrl('changelog'),
  title: 'Changelog',
  description: 'What changed in AEM Job Manager: current release line and unreleased work.',
  category: 'More',
  categorySlug: 'more',
  order: 1,
  kind: 'changelog',
  sourcePath: 'CHANGELOG.md',
  editUrl: `${EDIT_BASE}/CHANGELOG.md`,
};
changelogEntries.push(changelogEntry);
const archiveDir = path.join(contentRoot, 'docs/changelog/archive');
fs.mkdirSync(archiveDir, { recursive: true });
const archiveItems = archiveSections.map((section) => {
  const emDash = section.heading.indexOf('—');
  const enDash = section.heading.indexOf('–');
  const dashIndex = emDash === -1 ? enDash : enDash === -1 ? emDash : Math.min(emDash, enDash);
  const rawVersion = section.heading.slice(0, dashIndex === -1 ? section.heading.length : dashIndex).trim();
  const versionSlug = /^\d+(\.\d+)*$/.test(rawVersion) ? rawVersion.replace(/\./g, '-') : slugFor(rawVersion) || slugFor(section.heading);
  const route = `changelog/archive/${versionSlug}`;
  const body = `## ${section.heading}\n\n${section.lines.join('\n').trim()}\n\n<p class="archive-back"><a href="${docUrl('changelog/archive')}">← Back to the changelog archive</a></p>`;
  fs.writeFileSync(path.join(contentRoot, 'docs', `${route}.md`), frontmatter({ title: section.heading, description: `Archived release notes for AEM Job Manager ${section.heading}.`, pagefind: false }) + body);
  const rawBody = `# ${section.heading}\n\n${section.lines.join('\n').trim()}\n`;
  rawPages.set(route, rawBody);
  fs.mkdirSync(path.dirname(path.join(rawRoot, `${route}.md`)), { recursive: true });
  fs.writeFileSync(path.join(rawRoot, `${route}.md`), rawBody);
  changelogEntries.push({
    id: `docs/${route}`,
    route,
    url: docUrl(route),
    rawUrl: rawUrl(route),
    title: section.heading,
    description: `Archived release notes for AEM Job Manager ${section.heading}.`,
    category: 'More',
    categorySlug: 'more',
    order: 100,
    kind: 'changelog-archive',
    sourcePath: 'CHANGELOG.md',
    editUrl: `${EDIT_BASE}/CHANGELOG.md`,
  });
  return { title: section.heading, slug: versionSlug, route, url: docUrl(route) };
});
const archiveIndexLines = archiveItems.length
  ? archiveItems.map((item) => `- [${item.title}](${item.url})`).join('\n')
  : '_No older releases are recorded yet._';
const archiveIndexBody = `Older release notes are archived here and excluded from site search.\n\n${archiveIndexLines}\n\n<p class="archive-back"><a href="${docUrl('changelog')}">← Back to the current changelog</a></p>\n`;
fs.writeFileSync(path.join(contentRoot, 'docs/changelog/archive.md'), frontmatter({ title: 'Changelog archive', description: 'Older AEM Job Manager release notes, kept out of default site search.', pagefind: false }) + archiveIndexBody);
rawPages.set('changelog/archive', `# Changelog archive\n\n${archiveIndexBody}`);
fs.writeFileSync(path.join(rawRoot, 'changelog/archive.md'), rawPages.get('changelog/archive'));
changelogEntries.push({
  id: 'docs/changelog/archive',
  route: 'changelog/archive',
  url: docUrl('changelog/archive'),
  rawUrl: rawUrl('changelog/archive'),
  title: 'Changelog archive',
  description: 'Older AEM Job Manager release notes, kept out of default site search.',
  category: 'More',
  categorySlug: 'more',
  order: 101,
  kind: 'changelog-archive',
  sourcePath: 'CHANGELOG.md',
  editUrl: `${EDIT_BASE}/CHANGELOG.md`,
});

//
// Landing feature rows + curated start-here paths, all derived from frontmatter.
//
const landingByGroup = new Map(LANDING_GROUPS.map((g) => [g.id, []]));
for (const entry of normalEntries) {
  for (const item of entry.landing || []) {
    if (!landingByGroup.has(item.group)) throw new Error(`Unknown landing group ${JSON.stringify(item.group)} in ${entry.sourcePath}`);
    for (const field of ['title', 'blurb']) if (!item[field]) throw new Error(`Landing item missing ${field} in ${entry.sourcePath}`);
    landingByGroup.get(item.group).push({
      title: item.title,
      blurb: item.blurb,
      order: Number(item.order || 0),
      docTitle: entry.title,
      docUrl: entry.url,
      docRoute: entry.route,
      rawUrl: entry.rawUrl,
    });
  }
}
const landingGroups = LANDING_GROUPS.map((group) => ({
  ...group,
  items: landingByGroup.get(group.id).sort((a, b) => a.order - b.order || a.docTitle.localeCompare(b.docTitle)),
})).filter((g) => g.items.length);
const entryByRoute = new Map([...normalEntries, ...changelogEntries].map((e) => [e.route, e]));

const DEVELOPER_PATH = {
  title: 'Start here: the developer path',
  intro: 'Install the package, configure roles and topic scope, learn how the modules, exporters and servlets fit together, then build against the API and extend with the same test gates CI enforces.',
  steps: [
    'getting-started/install',
    'getting-started/configuration',
    'getting-started/development',
    'architecture/architecture',
    'reference/api',
    'reference/library-consumers',
    'contributing/extending',
    'contributing/testing',
  ],
};
for (const route of DEVELOPER_PATH.steps) {
  if (!entryByRoute.has(route)) throw new Error(`Developer path step ${route} is not a generated doc`);
}

function renderHubHtml() {
  const steps = DEVELOPER_PATH.steps.map((route, index) => {
    const entry = entryByRoute.get(route);
    return `<li><span class="hub-step-num mono">${String(index + 1).padStart(2, '0')}</span><a href="${entry.url}"><strong>${escapeHtml(entry.title)}</strong><span>${escapeHtml(entry.description)}</span></a></li>`;
  }).join('\n');
  const categoryCards = CATEGORY_ORDER.map((category) => {
    const entries = normalEntries.filter((e) => e.category === category && (e.kind === 'doc' || (e.kind === 'api' && e.route === 'reference/api')));
    const cardFor = (e) => `<a class="hub-doc-card" href="${e.url}">
  <strong>${escapeHtml(e.title)}</strong>
  <span>${escapeHtml(e.description)}</span>
</a>`;
    const visible = entries.slice(0, 4).map(cardFor).join('\n');
    const rest = entries.slice(4);
    const moreHtml = rest.length
      ? `<details class="hub-doc-more"><summary class="mono">Show ${rest.length} more guide${rest.length === 1 ? '' : 's'} in ${escapeHtml(category)}</summary><div class="hub-doc-grid">${rest.map(cardFor).join('\n')}</div></details>`
      : '';
    return `<div class="hub-category" id="hub-cat-${CATEGORY_SLUGS[category]}">
  <div class="hub-category-head"><h3>${escapeHtml(category)}</h3><span class="mono">${entries.length} guide${entries.length === 1 ? '' : 's'}</span></div>
  <div class="hub-doc-grid">${visible}</div>
  ${moreHtml}
</div>`;
  }).join('\n');
  return `<div class="hub-wrap">
  <p class="hub-lede">Developer documentation for AEM Job Manager: install and configure the console, understand the modules and request lifecycle, build against the HTTP API, and extend it with the same test gates CI enforces.</p>
  <section class="hub-path" aria-labelledby="hub-path-title">
    <div class="hub-path-head">
      <h2 id="hub-path-title">${escapeHtml(DEVELOPER_PATH.title)}</h2>
    </div>
    <ol class="hub-steps hub-steps--path">
${steps}
    </ol>
  </section>
  <div class="hub-all">
    <div class="hub-all-head"><h2>Every guide, grouped by concern</h2></div>
${categoryCards}
  </div>
</div>`;
}
const hubHtml = renderHubHtml();
fs.writeFileSync(path.join(contentRoot, 'docs/index.md'), frontmatter({ title: 'Developer documentation', description: 'Developer documentation for AEM Job Manager: install, configure, understand, integrate, extend and test the console.', tableOfContents: false }) + hubHtml + '\n');
const hubRaw = `# Developer documentation\n\nDeveloper documentation for AEM Job Manager: install, configure, understand, integrate, extend and test the console.\n\n## ${DEVELOPER_PATH.title}\n\n${DEVELOPER_PATH.steps.map((r, i) => `${i + 1}. [${entryByRoute.get(r).title}](${entryByRoute.get(r).url}) — ${entryByRoute.get(r).description}`).join('\n')}\n`;
rawPages.set('index', hubRaw);
fs.writeFileSync(path.join(rawRoot, 'index.md'), hubRaw);
const hubEntry = {
  id: 'docs/index',
  route: 'index',
  url: docUrl('index').replace(/index\/$/, ''),
  rawUrl: rawUrl('index'),
  title: 'Developer documentation',
  description: 'Developer documentation for AEM Job Manager: install, configure, understand, integrate, extend and test the console.',
  category: 'Home',
  categorySlug: 'home',
  order: 0,
  kind: 'hub',
  sourcePath: null,
  editUrl: null,
};

//
// Sidebar, generated metadata, raw markdown / LLM endpoints.
//
const byId = {};
for (const entry of [hubEntry, ...normalEntries, ...apiEntries, ...changelogEntries]) {
  const value = {
    id: entry.id,
    route: entry.route,
    url: entry.url,
    rawUrl: entry.rawUrl,
    title: entry.title,
    description: entry.description,
    category: entry.category,
    kind: entry.kind,
    sourcePath: entry.sourcePath,
    editUrl: entry.editUrl,
    api: entry.api || null,
  };
  byId[entry.id] = value;
  if (entry.id.endsWith('/index')) byId[entry.id.slice(0, -'/index'.length)] = value;
}
const sidebar = [
  { label: 'Docs home', link: '/docs/' },
  ...CATEGORY_ORDER.filter((c) => c !== 'Reference' && c !== 'Contributing').map((category) => ({
    label: category,
    collapsed: true,
    items: normalEntries.filter((e) => e.category === category).sort((a, b) => a.order - b.order).map((e) => ({ label: e.title, slug: e.id })),
  })),
  {
    label: 'Reference',
    collapsed: true,
    items: normalEntries.filter((e) => e.category === 'Reference').sort((a, b) => a.order - b.order).map((e) => ({ label: e.title, slug: e.id })),
  },
  {
    label: 'HTTP API',
    collapsed: true,
    items: apiGroupsSorted.map((group) => ({
      label: group.label,
      collapsed: true,
      items: apiEntries.filter((e) => e.api.group === group.id).sort((a, b) => a.order - b.order).map((e) => ({ label: e.title, slug: e.id })),
    })),
  },
  {
    label: 'Contributing',
    collapsed: true,
    items: normalEntries.filter((e) => e.category === 'Contributing').sort((a, b) => a.order - b.order).map((e) => ({ label: e.title, slug: e.id })),
  },
  { label: 'Changelog', link: '/docs/changelog/' },
];

const configCount = configIndex.length;
const docsIndex = {
  siteBase: SITE_BASE,
  landingGroups,
  developerPath: {
    title: DEVELOPER_PATH.title,
    intro: DEVELOPER_PATH.intro,
    steps: DEVELOPER_PATH.steps.map((route) => {
      const e = entryByRoute.get(route);
      return { title: e.title, description: e.description, url: e.url, route: e.route };
    }),
  },
  categories: CATEGORY_ORDER.map((category) => ({
    label: category,
    slug: CATEGORY_SLUGS[category],
    docs: normalEntries.filter((e) => e.category === category).sort((a, b) => a.order - b.order).map((e) => ({
      title: e.title, description: e.description, url: e.url, kind: e.kind,
    })),
  })),
  docs: [...normalEntries, ...changelogEntries].map((e) => ({
    id: e.id, route: e.route, url: e.url, title: e.title, description: e.description, category: e.category, order: e.order, kind: e.kind,
  })),
  apiPages: apiEntries.map((e) => ({ id: e.id, route: e.route, url: e.url, title: e.title, description: e.description, group: e.api.group, groupLabel: e.api.groupLabel, methods: e.api.methods, paths: e.api.paths, formats: e.api.formats, order: e.order })),
  totals: {
    guides: normalEntries.filter((e) => e.kind === 'doc').length,
    docsIncludingHub: normalEntries.filter((e) => e.kind === 'doc').length,
    apiPages: apiEntries.length,
    configKeys: configCount,
    categories: CATEGORY_ORDER.length,
    changelogEntries: clSections.length,
  },
  rawUrl: rawUrl('index'),
};
fs.writeFileSync(path.join(generatedRoot, 'docs-index.json'), JSON.stringify(docsIndex, null, 2));
fs.writeFileSync(path.join(generatedRoot, 'by-id.json'), JSON.stringify(byId, null, 2));
fs.writeFileSync(path.join(generatedRoot, 'sidebar.json'), JSON.stringify(sidebar, null, 2));
fs.writeFileSync(path.join(generatedRoot, 'config-index.json'), JSON.stringify(configIndex, null, 2));
// Raw markdown for every docs route already written above. Add llms.txt / llms-full.txt / robots.txt.
const siteOrigin = trimTrailingSlashes((process.env.SITE_URL || '').trim());
const absUrl = (p) => (siteOrigin ? `${siteOrigin}${p}` : p);
function rawLinkFor(entry) { return absUrl(entry.rawUrl); }
const llmsLines = ['# AEM Job Manager', '', '> An operations console for Apache Sling jobs on AEM as a Cloud Service: inspect, stop, retry, requeue and audit without SSH, JMX or the Felix console.', '', 'Every link below points to clean Markdown generated from the canonical repository docs.', ''];
const categoryForLlms = [...CATEGORY_ORDER, 'HTTP API', 'Changelog'];
for (const category of categoryForLlms) {
  const entries = category === 'HTTP API'
    ? [apiOverviewEntry, ...apiEntries]
    : category === 'Changelog'
      ? [changelogEntry]
      : normalEntries.filter((e) => e.category === category);
  if (!entries.length) continue;
  llmsLines.push(`## ${category}`, '');
  for (const e of entries) llmsLines.push(`- [${e.title}](${rawLinkFor(e)}): ${e.description}`);
  llmsLines.push('');
}
llmsLines.push('## Optional', '', `- [Full documentation corpus](${absUrl(withBase('llms-full.txt'))}): every public guide and split API page in one plain-text file.`, '');
fs.writeFileSync(path.join(publicRoot, 'llms.txt'), llmsLines.join('\n'));

const sitemapUrl = `${siteOrigin || 'http://localhost:4321'}${withBase('sitemap-index.xml')}`;
fs.writeFileSync(path.join(publicRoot, 'robots.txt'), `User-agent: *\nAllow: /\n\nSitemap: ${sitemapUrl}\n`);

const fullParts = ['# AEM Job Manager — full documentation corpus', '', 'Generated from the canonical repository docs and CHANGELOG. API pages are split per resource.', ''];
const fullOrder = ['index', ...normalEntries.map((e) => e.route), 'reference/api', ...apiEntries.map((e) => e.route), 'changelog'];
for (const route of fullOrder) {
  if (route === 'index') continue;
  const body = rawPages.get(route);
  if (!body) continue;
  const entry = [...normalEntries, apiOverviewEntry, ...apiEntries, changelogEntry].find((e) => e.route === route);
  fullParts.push('---', '', `Source: ${entry?.url || docUrl(route)}`, '', body.trim(), '');
}
fs.writeFileSync(path.join(publicRoot, 'llms-full.txt'), fullParts.join('\n'));

console.log(`Synced ${normalEntries.filter((e) => e.kind === 'doc').length} guides, ${apiEntries.length} API pages, ${configCount} OSGi keys.`);
console.log(`Developer path: ${DEVELOPER_PATH.steps.length} steps.`);
console.log(`Changelog: ${currentSections.length} current section(s), ${archiveSections.length} archived release(s).`);
