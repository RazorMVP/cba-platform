// No date taken from toISOString(): `npm run test:scripts` (node --test, CI: Lint & Test — blocking,
// unlike `ng lint`). toISOString() is the UTC instant, so its first ten characters are the UTC date:
// between 00:00 and 01:00 in Lagos that is yesterday, and a repayment, write-off or GL closure
// defaulted to it is back-dated. Use toIsoDate(date) from src/app/shared/ui/form-field/dmy-date.ts.
import assert from 'node:assert/strict';
import { readdirSync, readFileSync } from 'node:fs';
import { join, relative } from 'node:path';
import { test } from 'node:test';

const WEB = join(import.meta.dirname, '..');
const APP = join(WEB, 'src', 'app');

/** toISOString() cut down to its date part: .slice(0, 10), .substring(0, 10), .substr(0, 10), .split('T')[0]. */
const UTC_DATE = /toISOString\(\)\s*\.\s*(?:(?:slice|substring|substr)\(\s*0\s*,\s*10\s*\)|split\(\s*(['"`])T\1\s*\))/g;

/** 1-based line numbers where `source` takes a date from toISOString(). */
export function utcDateLines(source) {
  return [...source.matchAll(UTC_DATE)].map(m => source.slice(0, m.index).split('\n').length);
}

function* sourceFiles(dir) {
  for (const entry of readdirSync(dir, { withFileTypes: true })) {
    const path = join(dir, entry.name);
    if (entry.isDirectory()) yield* sourceFiles(path);
    else if (/\.(ts|html)$/.test(entry.name) && !entry.name.endsWith('.spec.ts')) yield path;
  }
}

test('utcDateLines finds every way of cutting the date out of toISOString()', () => {
  const src = [
    "a = new Date().toISOString().slice(0, 10);",
    "b = d.toISOString().substring(0,10);",
    "c = d.toISOString()",
    "  .split('T')[0];",
    'e = d.toISOString().split("T")[0];',
    "f = d.toISOString().substr(0, 10);",
    "ok = toIsoDate(new Date());",
    "ok2 = d.toISOString();  // a full timestamp is fine",
  ].join('\n');
  assert.deepEqual(utcDateLines(src), [1, 2, 3, 5, 6]);
});

test('no screen takes today\'s date from toISOString() (use toIsoDate)', () => {
  const found = [];
  for (const file of sourceFiles(APP)) {
    for (const line of utcDateLines(readFileSync(file, 'utf8'))) found.push(`${relative(WEB, file)}:${line}`);
  }
  assert.deepEqual(found, [], `UTC date (a day early before 01:00 Lagos) — use toIsoDate(date) from shared/ui/form-field/dmy-date:\n  ${found.join('\n  ')}`);
});
