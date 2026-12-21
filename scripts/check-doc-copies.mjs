#!/usr/bin/env node
// Fails when a published API document isn't a byte copy of its source in docs/.
//
// The API reference pages and the Postman collection are edited in docs/ and copied into
// the two Docusaurus sites (docs-site/static/, partner-docs/static/), which can only serve
// files inside their own folder. Nothing checked the copies: partner-docs' Postman
// collection stopped being copied after #228 and its card API reference after Session 117,
// so partners read documentation months out of date (fixed in cont. 140, #399).
//
// Runs on every pull request in security-scan.yml (Dependency Review job), and locally:
//   node scripts/check-doc-copies.mjs           check
//   node scripts/check-doc-copies.mjs --write   copy every source over its published copies
//
// A new published copy goes in COPIES below.

import { copyFileSync, existsSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = fileURLToPath(new URL('..', import.meta.url));

/** Source in docs/ → the files that must equal it. */
const COPIES = {
  'docs/api-reference.html': ['docs-site/static/api-reference.html'],
  'docs/card-api-reference.html': [
    'docs-site/static/card-api-reference.html',
    'partner-docs/static/card-api-reference.html',
  ],
  'docs/partner-api-reference.html': [
    'docs-site/static/partner-api-reference.html',
    'partner-docs/static/partner-api-reference.html',
  ],
  'docs/cba-postman-collection-v2.json': [
    'docs-site/static/postman/cba-postman-collection-v2.json',
    'partner-docs/static/postman/cba-postman-collection-v2.json',
  ],
};

const write = process.argv.includes('--write');
const problems = [];
let checked = 0;

for (const [source, copies] of Object.entries(COPIES)) {
  const src = join(ROOT, source);
  if (!existsSync(src)) {
    problems.push(`${source}: source missing`);
    continue;
  }
  const want = readFileSync(src);
  for (const copy of copies) {
    const dst = join(ROOT, copy);
    checked++;
    if (existsSync(dst) && readFileSync(dst).equals(want)) continue;
    if (write) {
      copyFileSync(src, dst);
      console.log(`copied ${source} → ${copy}`);
    } else {
      problems.push(`${copy}: ${existsSync(dst) ? 'differs from' : 'missing, should be a copy of'} ${source}`);
    }
  }
}

if (problems.length) {
  console.error('Published API documents out of step with docs/:');
  for (const p of problems) console.error(`  - ${p}`);
  console.error('\nEdit the source in docs/, then run: node scripts/check-doc-copies.mjs --write');
  process.exit(1);
}
console.log(`doc copies: ${checked} published copies match their docs/ source`);
