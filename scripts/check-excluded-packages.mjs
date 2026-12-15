#!/usr/bin/env node
// Fails when a package excluded for licence reasons is a dependency of any npm app,
// directly (package.json) or indirectly (package-lock.json).
//
// Decision cont. 75 (2026-12-15, CLAUDE.md "UI stack" row): paid-licence UI packages
// are excluded. Dependency Review's deny-packages/deny-groups (security-scan.yml)
// blocks a PR that ADDS one; this script checks what is already there, and runs
// locally too: `node scripts/check-excluded-packages.mjs`.
//
// To change the list, change the decision in CLAUDE.md first, then here and in
// security-scan.yml together.

import { existsSync, readFileSync } from 'node:fs';
import { join, resolve } from 'node:path';

const EXCLUDED = [
  {
    names: ['primeng'],
    scopes: ['@primeng', '@primeui', '@primeuix'],
    reason:
      'PrimeNG 22+ is commercial ("PrimeUI License"): it needs a licence key and shows a ' +
      'licence notice in deployed apps without one. The last MIT release (21.x) does not ' +
      'support Angular 22.',
  },
  {
    names: ['ag-grid-enterprise', 'ag-grid-charts-enterprise'],
    scopes: ['@ag-grid-enterprise'],
    reason:
      'AG Grid Enterprise is a paid per-developer licence. Use AG Grid Community ' +
      '(ag-grid-community / ag-grid-angular, MIT); exports stay server-side.',
  },
];

const APPS = ['web', 'partner-portal', 'docs-site', 'partner-docs'];

function ruleFor(name) {
  return EXCLUDED.find(
    (rule) => rule.names.includes(name) || rule.scopes.some((scope) => name.startsWith(`${scope}/`)),
  );
}

function readJson(path) {
  return JSON.parse(readFileSync(path, 'utf8'));
}

// package-lock v2/v3: keys like "node_modules/a/node_modules/@scope/b".
function lockfileNames(lock) {
  return Object.keys(lock.packages ?? {})
    .filter((key) => key.includes('node_modules/'))
    .map((key) => key.slice(key.lastIndexOf('node_modules/') + 'node_modules/'.length));
}

function manifestNames(pkg) {
  return ['dependencies', 'devDependencies', 'peerDependencies', 'optionalDependencies']
    .flatMap((field) => Object.keys(pkg[field] ?? {}));
}

const root = resolve(process.argv[2] ?? '.');
const findings = [];
let checked = 0;

for (const app of APPS) {
  for (const [file, namesOf] of [
    ['package.json', manifestNames],
    ['package-lock.json', lockfileNames],
  ]) {
    const path = join(root, app, file);
    if (!existsSync(path)) continue;
    checked++;
    for (const name of new Set(namesOf(readJson(path)))) {
      const rule = ruleFor(name);
      if (rule) findings.push({ path: join(app, file), name, reason: rule.reason });
    }
  }
}

if (checked === 0) {
  console.error(`No package.json or package-lock.json found under ${root} — wrong directory?`);
  process.exit(2);
}

if (findings.length > 0) {
  console.error('Excluded packages found (licence decision, CLAUDE.md "UI stack" row):\n');
  for (const { path, name, reason } of findings) {
    console.error(`  ${path}: ${name}\n      ${reason}\n`);
  }
  process.exit(1);
}

console.log(`No excluded packages in ${checked} manifest/lockfile(s) across ${APPS.join(', ')}.`);
