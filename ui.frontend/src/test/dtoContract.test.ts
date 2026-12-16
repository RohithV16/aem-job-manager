import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import ts from 'typescript';
import { describe, expect, it } from 'vitest';

/**
 * F8.3: the TypeScript half of the DTO contract. `core/src/test/resources/contract/dto-contract.json`
 * is checked in and read by both this test and the Java `DtoContractTest`. A field renamed in
 * `types.ts` but not in the fixture (or vice versa) fails here; a field renamed in the Java
 * record fails the Java test first, before the SPA build.
 */
interface DtoEntry {
  dto: string;
  ts: string;
  fields: string[];
  /** Fields composed by the Sling model on top of the DTO, e.g. HealthModel's readiness block. */
  tsExtras?: string[];
}

interface Contract {
  generatedFrom: string;
  measuredOn: string;
  dtos: DtoEntry[];
  excluded: Array<{ dto: string; reason: string }>;
}

const root = resolve(process.cwd(), '..');
const contract = JSON.parse(
  readFileSync(resolve(root, 'core/src/test/resources/contract/dto-contract.json'), 'utf8'),
) as Contract;

function interfaceFields(source: string, name: string): string[] {
  const file = ts.createSourceFile('types.ts', source, ts.ScriptTarget.Latest, true, ts.ScriptKind.TS);
  let found: string[] | null = null;
  const visit = (node: ts.Node) => {
    if (ts.isInterfaceDeclaration(node) && node.name.text === name) {
      found = [];
      for (const member of node.members) {
        if ((ts.isPropertySignature(member) || ts.isMethodSignature(member)) && member.name) {
          if (ts.isIdentifier(member.name) || ts.isStringLiteral(member.name)) {
            found.push(member.name.text);
          }
        }
      }
    }
    ts.forEachChild(node, visit);
  };
  visit(file);
  if (found === null) {
    throw new Error(`types.ts has no interface '${name}'`);
  }
  return found;
}

describe('DTO ↔ TypeScript contract (F8.3)', () => {
  const types = readFileSync(resolve(root, 'ui.frontend/src/api/types.ts'), 'utf8');

  it('names a Java source that exists', () => {
    expect(() => readFileSync(resolve(root, contract.generatedFrom), 'utf8')).not.toThrow();
    expect(contract.measuredOn).toMatch(/^\d{4}-\d{2}-\d{2}$/);
    expect(contract.dtos.length).toBeGreaterThan(20);
  });

  it.each(contract.dtos)('$dto maps to interface $ts with no drift', (entry) => {
    const tsFields = interfaceFields(types, entry.ts);
    const expected = new Set([...entry.fields, ...(entry.tsExtras ?? [])]);
    expect([...tsFields].sort()).toEqual([...expected].sort());
  });

  it('classifies every excluded DTO with a reason', () => {
    for (const excluded of contract.excluded) {
      expect(excluded.reason.length).toBeGreaterThan(10);
    }
  });
});
