import { readFileSync, readdirSync } from 'node:fs';
import { dirname, join, relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { describe, expect, it } from 'vitest';

/**
 * Static regression guards for the security-shaped configuration that no unit test can otherwise
 * reach: the repoinit ACLs, the service-user mapping, every OSGi `.cfg.json` and the dispatcher
 * filter fragment. These run in the ordinary `npm test` / `mvn verify` loop, so a weakened ACL or a
 * re-introduced dispatcher `allow` fails the build instead of shipping.
 */
const repoRoot = resolve(dirname(fileURLToPath(import.meta.url)), '../../..');

const UI_CONFIG = join(repoRoot, 'ui.config');
const OSGICONFIG = join(
  UI_CONFIG,
  'src/main/content/jcr_root/apps/aem-job-manager/osgiconfig/config',
);
const REPOINIT = join(
  OSGICONFIG,
  'org.apache.sling.jcr.repoinit.RepositoryInitializer~aem-job-manager.cfg.json',
);
const SERVICE_USER_MAPPING = join(
  OSGICONFIG,
  'org.apache.sling.serviceusermapping.impl.ServiceUserMapperImpl.amended~aem-job-manager.cfg.json',
);
const DISPATCHER_FILTERS = join(repoRoot, 'docs/dispatcher/ajm_filters.any');

function rel(absolutePath: string): string {
  return relative(repoRoot, absolutePath);
}

function walk(dir: string, matches: (name: string) => boolean): string[] {
  const found: string[] = [];
  for (const entry of readdirSync(dir, { withFileTypes: true })) {
    const full = join(dir, entry.name);
    if (entry.isDirectory()) {
      if (entry.name === 'target' || entry.name === 'node_modules') continue;
      found.push(...walk(full, matches));
    } else if (matches(entry.name)) {
      found.push(full);
    }
  }
  return found;
}

/** Fails with the offending items listed, so the diff reads as "what is missing". */
function expectNone(missing: string[], description: string): void {
  expect(missing, `${description} — missing/unexpected: ${missing.join(' | ') || '(none)'}`).toEqual(
    [],
  );
}

// ---------------------------------------------------------------------------
// repoinit
// ---------------------------------------------------------------------------

type Operation = 'allow' | 'deny';

interface AclStatement {
  operation: Operation;
  privileges: string[];
  path: string;
}

interface AclBlock {
  principal: string;
  statements: AclStatement[];
  /** The raw `set ACL for … end` text, so a test can prove a statement sits inside this block. */
  source: string;
}

const repoinitRaw = readFileSync(REPOINIT, 'utf8');
// Parsed defensively so a syntax error surfaces as one readable assertion instead of aborting the
// whole file at import time with no test name attached.
let repoinitParseError: Error | null = null;
let repoinit: { scripts?: string[] } = {};
try {
  repoinit = JSON.parse(repoinitRaw) as { scripts?: string[] };
} catch (error) {
  repoinitParseError = error as Error;
}
const scripts = repoinit.scripts ?? [];
const scriptText = scripts.join('\n');

function parseAclBlocks(script: string): AclBlock[] {
  const blocks: AclBlock[] = [];
  let current: AclBlock | null = null;

  for (const rawLine of script.split('\n')) {
    const line = rawLine.trim();
    if (!current) {
      const open = /^set ACL for (\S+)$/.exec(line);
      if (open) {
        current = { principal: open[1], statements: [], source: '' };
      }
      continue;
    }
    current.source += `${line}\n`;
    if (line === 'end') {
      blocks.push(current);
      current = null;
      continue;
    }
    const statement = /^(allow|deny) (\S+) on (\S+)$/.exec(line);
    if (statement) {
      current.statements.push({
        operation: statement[1] as Operation,
        privileges: statement[2].split(',').map((privilege) => privilege.trim()),
        path: statement[3],
      });
    }
  }
  if (current) {
    throw new Error(`repoinit block for "${current.principal}" is missing its \`end\``);
  }
  return blocks;
}

// Collected defensively: a malformed ACL block fails one named test rather than aborting collection.
let aclBlocks: AclBlock[] = [];
let aclParseError: Error | null = null;
try {
  aclBlocks = parseAclBlocks(scriptText);
} catch (error) {
  aclParseError = error as Error;
}

function blocksFor(principal: string): AclBlock[] {
  return aclBlocks.filter((block) => block.principal === principal);
}

function statementsFor(principal: string, operation: Operation, path: string): AclStatement[] {
  return blocksFor(principal)
    .flatMap((block) => block.statements)
    .filter((statement) => statement.operation === operation && statement.path === path);
}

/** `jcr:write` is the shorthand used on writable stores; append-only/read ACLs spell privileges out. */
function coversWrite(statement: AclStatement): boolean {
  const privileges = statement.privileges;
  return (
    privileges.includes('jcr:write') ||
    ['jcr:addChildNodes', 'jcr:modifyProperties', 'jcr:removeNode'].every((privilege) =>
      privileges.includes(privilege),
    )
  );
}

describe('repoinit ACLs', () => {
  it('parses and declares a meaningful number of scripts', () => {
    expect(
      repoinitParseError?.message ?? null,
      `${rel(REPOINIT)} must be valid JSON`,
    ).toBeNull();
    expect(aclParseError?.message ?? null, 'repoinit ACL blocks must parse').toBeNull();
    expect(Array.isArray(repoinit.scripts), `${rel(REPOINIT)} must expose a "scripts" array`).toBe(
      true,
    );
    expect(scripts.length, 'repoinit script count').toBeGreaterThan(5);
    expect(aclBlocks.length, 'parsed `set ACL` blocks').toBeGreaterThanOrEqual(6);
  });

  it.each([
    ['/var/aem-job-manager', 'jcr:read,jcr:write'],
    ['/conf/aem-job-manager', 'jcr:read,jcr:write'],
  ])('everyone is denied %s at the repository root', (path, expectedPrivileges) => {
    // Scoped to `everyone` blocks only: the same path appears in per-service-user blocks above.
    const blocks = blocksFor('everyone');
    expect(blocks.length, 'the repoinit must contain `everyone` ACL blocks').toBeGreaterThan(0);

    const denials = statementsFor('everyone', 'deny', path);
    expect(denials.length, `no \`everyone\` deny statement for ${path}`).toBeGreaterThan(0);

    const covering = denials.filter(
      (statement) =>
        statement.privileges.includes('jcr:read') && coversWrite(statement),
    );
    expect(
      covering.length,
      `everyone must be denied read+write on ${path} (expected ${expectedPrivileges})`,
    ).toBeGreaterThan(0);

    // Prove the statement is textually inside an `everyone` block, not merely present somewhere.
    const inBlock = blocks.filter((block) =>
      new RegExp(`deny\\s+${expectedPrivileges}\\s+on\\s+${path}\\b`).test(block.source),
    );
    expect(
      inBlock.length,
      `\`deny ${expectedPrivileges} on ${path}\` must appear inside a \`set ACL for everyone\` block`,
    ).toBeGreaterThan(0);
  });

  it('denies everyone read on the installed /apps console tree', () => {
    const denials = statementsFor('everyone', 'deny', '/apps/aem-job-manager');
    expect(
      denials.filter((statement) => statement.privileges.includes('jcr:read')).length,
      'everyone must be denied jcr:read on /apps/aem-job-manager',
    ).toBeGreaterThan(0);

    const inBlock = blocksFor('everyone').filter((block) =>
      /deny\s+jcr:read\s+on\s+\/apps\/aem-job-manager\b/.test(block.source),
    );
    expect(
      inBlock.length,
      '`deny jcr:read on /apps/aem-job-manager` must appear inside a `set ACL for everyone` block',
    ).toBeGreaterThan(0);
  });

  it('denies the read service user on quarantine', () => {
    const denials = statementsFor('aem-job-manager-read', 'deny', '/var/aem-job-manager/quarantine');
    expect(
      denials.filter((statement) => statement.privileges.includes('jcr:read')).length,
      'aem-job-manager-read must be denied jcr:read on /var/aem-job-manager/quarantine',
    ).toBeGreaterThan(0);
  });

  it.each(['audit', 'requests', 'redrive-requests', 'elevation'])(
    'denies the read service user read+write on /var/aem-job-manager/%s',
    (segment) => {
      const path = `/var/aem-job-manager/${segment}`;
      const denials = statementsFor('aem-job-manager-read', 'deny', path);
      expect(denials.length, `aem-job-manager-read has no deny statement for ${path}`).toBeGreaterThan(
        0,
      );
      expect(
        denials.filter((statement) => statement.privileges.includes('jcr:read')).length,
        `aem-job-manager-read must be denied jcr:read on ${path}`,
      ).toBeGreaterThan(0);
      expect(
        denials.filter(coversWrite).length,
        `aem-job-manager-read must be denied write on ${path}`,
      ).toBeGreaterThan(0);
    },
  );

  it('denies the read service user read on /var/aem-job-manager/notify', () => {
    const denials = statementsFor('aem-job-manager-read', 'deny', '/var/aem-job-manager/notify');
    expect(
      denials.filter((statement) => statement.privileges.includes('jcr:read')).length,
      'aem-job-manager-read must be denied jcr:read on /var/aem-job-manager/notify',
    ).toBeGreaterThan(0);
  });

  it('creates every path the code depends on', () => {
    const created = new Set<string>();
    for (const script of scripts) {
      for (const line of script.split('\n')) {
        const match = /^create path \(([^)]+)\) (\S+)$/.exec(line.trim());
        if (match) {
          created.add(match[2]);
        }
      }
    }

    const required = [
      '/var/aem-job-manager',
      '/var/aem-job-manager/audit',
      '/var/aem-job-manager/requests',
      '/var/aem-job-manager/redrive-requests',
      '/var/aem-job-manager/elevation',
      '/var/aem-job-manager/quarantine',
      '/var/aem-job-manager/notify',
      '/conf/aem-job-manager',
      '/conf/aem-job-manager/ownership',
      '/conf/aem-job-manager/views',
    ];
    expectNone(
      required.filter((path) => !created.has(path)).map((path) => `${path} (create path)`),
      'repoinit must declare these paths',
    );
  });
});

// ---------------------------------------------------------------------------
// service user mapping
// ---------------------------------------------------------------------------

interface MappingEntry {
  key: string;
  users: string[];
}

function mappedUsers(entry: string): MappingEntry {
  const separator = entry.lastIndexOf('=');
  expect(separator, `mapping entry "${entry}" must contain '='`).toBeGreaterThan(0);

  const key = entry.slice(0, separator).trim();
  expect(key, `mapping key "${key}" must be "<bundleSymbolicName>:<subServiceName>"`).toContain(':');

  const value = entry.slice(separator + 1).trim();
  const inner =
    value.startsWith('[') && value.endsWith(']') ? value.slice(1, -1) : value;
  return {
    key,
    users: inner
      .split(',')
      .map((user) => user.trim())
      .filter((user) => user.length > 0),
  };
}

describe('service user mapping', () => {
  const mappingRaw = readFileSync(SERVICE_USER_MAPPING, 'utf8');
  let mapping: { 'user.mapping'?: string[] } = {};
  let mappingParseError: Error | null = null;
  try {
    mapping = JSON.parse(mappingRaw) as { 'user.mapping'?: string[] };
  } catch (error) {
    mappingParseError = error as Error;
  }
  const entries = (mapping['user.mapping'] ?? []).map(mappedUsers);
  const mapped = entries.flatMap((entry) => entry.users);

  const createdUsers = new Set<string>();
  for (const script of scripts) {
    for (const line of script.split('\n')) {
      const match = /^create service user (\S+)/.exec(line.trim());
      if (match) {
        createdUsers.add(match[1]);
      }
    }
  }

  it('parses and maps every sub-service to exactly one user', () => {
    expect(
      mappingParseError?.message ?? null,
      `${rel(SERVICE_USER_MAPPING)} must be valid JSON`,
    ).toBeNull();
    expect(Array.isArray(mapping['user.mapping']), `${rel(SERVICE_USER_MAPPING)} must expose "user.mapping"`).toBe(
      true,
    );
    expect(entries.length, 'mapped sub-services').toBeGreaterThanOrEqual(4);
    expectNone(
      entries.filter((entry) => entry.users.length !== 1).map((entry) => entry.key),
      'every mapping entry must resolve to exactly one service user',
    );
    expect(new Set(mapped).size, 'mapped user names must be distinct').toBe(mapped.length);
  });

  it('creates every mapped service user in repoinit', () => {
    expectNone(
      [...new Set(mapped)].filter((user) => !createdUsers.has(user)).map((user) => `${user} (create service user)`),
      'mapped service users must be created by repoinit',
    );
  });

  it('maps every service user repoinit creates', () => {
    expectNone(
      [...createdUsers].filter((user) => !mapped.includes(user)).map((user) => `${user} (user.mapping)`),
      'repoinit must not create service users that the mapping never references',
    );
  });
});

// ---------------------------------------------------------------------------
// OSGi configurations
// ---------------------------------------------------------------------------

describe('OSGi configuration files', () => {
  const configFiles = walk(UI_CONFIG, (name) => name.endsWith('.cfg.json')).sort();

  it('finds the expected configuration files', () => {
    expect(configFiles.length, 'no ui.config/**/*.cfg.json files found').toBeGreaterThanOrEqual(3);
    expect(
      configFiles.map(rel),
      'the repoinit and service-user mapping configurations must ship',
    ).toEqual(expect.arrayContaining([rel(REPOINIT), rel(SERVICE_USER_MAPPING)]));
  });

  it.each(configFiles.map((file) => [rel(file), file] as const))(
    '%s parses as JSON',
    (_name, file) => {
      const source = readFileSync(file, 'utf8');
      let parsed: unknown;
      try {
        parsed = JSON.parse(source);
      } catch (error) {
        throw new Error(`${rel(file)} is not valid JSON: ${(error as Error).message}`);
      }
      expect(
        typeof parsed === 'object' && parsed !== null && !Array.isArray(parsed),
        `${rel(file)} must contain a JSON object (OSGi configuration map)`,
      ).toBe(true);
    },
  );
});

// ---------------------------------------------------------------------------
// dispatcher filters
// ---------------------------------------------------------------------------

interface FilterRule {
  id: string;
  type: string;
  path?: string;
  url?: string;
}

function parseFilterRules(source: string): FilterRule[] {
  const code = source
    .split('\n')
    .filter((line) => !line.trim().startsWith('$'))
    .join('\n')
    .replace(/#[^\n]*/g, '');

  return [...code.matchAll(/\/(\w+)\s*\{([^}]*)\}/g)].map((match) => {
    const properties = new Map<string, string>();
    for (const property of match[2].matchAll(/(\w+)\s+"([^"]*)"/g)) {
      properties.set(property[1], property[2]);
    }
    return {
      id: match[1],
      type: properties.get('type') ?? '',
      path: properties.get('path'),
      url: properties.get('url'),
    };
  });
}

describe('dispatcher filters', () => {
  const filterRules = parseFilterRules(readFileSync(DISPATCHER_FILTERS, 'utf8'));

  it('parses every rule with a type', () => {
    expect(filterRules.length, `${rel(DISPATCHER_FILTERS)} declares no rules`).toBeGreaterThan(5);
    expectNone(
      filterRules.filter((rule) => rule.type.length === 0).map((rule) => `/${rule.id}`),
      'every dispatcher rule must declare a /type',
    );
    expectNone(
      filterRules
        .filter((rule) => rule.path === undefined && rule.url === undefined)
        .map((rule) => `/${rule.id}`),
      'every dispatcher rule must match a /path or /url',
    );
  });

  it('uses unique rule identifiers', () => {
    const duplicateIds = filterRules
      .map((rule) => rule.id)
      .filter((id, index, ids) => ids.indexOf(id) !== index);
    expectNone(duplicateIds.map((id) => `/${id}`), 'dispatcher rule ids must be unique');
  });

  it('never allows anything', () => {
    // This fragment is include-last, so it must contain only denies.
    expectNone(
      filterRules.filter((rule) => rule.type !== 'deny').map((rule) => `/${rule.id} (${rule.type})`),
      'ajm_filters.any must only contain /type "deny" rules',
    );
  });

  it.each([
    '/apps/aem-job-manager*',
    '/apps/*/aem-job-manager*',
    '/apps/*/jcr:content/api*',
    '/apps/*/_jcr_content/api*',
    '/conf/aem-job-manager*',
    '/var/aem-job-manager*',
  ])('denies %s', (path) => {
    expect(
      filterRules.some((rule) => rule.path === path && rule.type === 'deny'),
      `ajm_filters.any has no \`/type "deny" /path "${path}"\` rule — the console tree would be served by the CDN`,
    ).toBe(true);
  });

  it('contains only the supported path rules', () => {
    const supported = new Set([
      '/apps/aem-job-manager*',
      '/apps/*/aem-job-manager*',
      '/apps/*/jcr:content/api*',
      '/apps/*/_jcr_content/api*',
      '/conf/aem-job-manager*',
      '/var/aem-job-manager*',
    ]);
    expect(filterRules.every((rule) => rule.path !== undefined && supported.has(rule.path))).toBe(true);
  });
});
