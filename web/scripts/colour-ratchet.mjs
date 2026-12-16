// Hard-coded colour ratchet (restyle phase 3, plan docs/plans/2026-12-16-restyle-phase-3-screens.md).
//
// Counts hard-coded colours (hex, rgb()/rgba()) per file under src/app: in stylesheets, in template
// styles (style="…", [style.x], [ngStyle], SVG paint attributes) and in TypeScript string literals
// (spec files excluded). design-tokens/colour-baseline.json holds the counts; a count may only fall.
// Phase 4 (cut-over) needs every count at zero — a hard-coded colour ignores the v2 theme.
//
//   npm run tokens:check                       runs check(): fails if a count rose, a new file has one,
//                                              or a count fell without the baseline being lowered
//   node scripts/colour-ratchet.mjs --update   write today's counts (refuses to raise any)
//   node scripts/colour-ratchet.mjs            print the counts, highest first
import { readFileSync, readdirSync, writeFileSync } from 'node:fs';
import { join, relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { WEB, htmlColours, scssColours, tsColours } from './colours.mjs';

export const BASELINE = join(WEB, 'design-tokens/colour-baseline.json');

/** { 'src/app/…': count } for every file under `root` with at least one hard-coded colour. */
export function countColours(root = join(WEB, 'src/app')) {
  const counts = {};
  const walk = (dir) => {
    for (const entry of readdirSync(dir, { withFileTypes: true })) {
      const path = join(dir, entry.name);
      if (entry.isDirectory()) { walk(path); continue; }
      const finder = entry.name.endsWith('.scss') ? scssColours
        : entry.name.endsWith('.html') ? htmlColours
        : entry.name.endsWith('.ts') && !entry.name.endsWith('.spec.ts') ? tsColours
        : null;
      if (!finder) continue;
      const n = finder(readFileSync(path, 'utf8')).length;
      if (n) counts[relative(WEB, path)] = n;
    }
  };
  walk(root);
  return Object.fromEntries(Object.entries(counts).sort(([a], [b]) => a.localeCompare(b)));
}

const readBaseline = () => JSON.parse(readFileSync(BASELINE, 'utf8')).files;
const total = (counts) => Object.values(counts).reduce((a, b) => a + b, 0);

/** { rose: ['file: 3 → 4 …'], lower: ['file'] } — `rose` must stay empty; `lower` means lower the baseline. */
export function compare(baseline, current) {
  const rose = [];
  const lower = [];
  for (const [file, n] of Object.entries(current)) {
    const was = baseline[file] ?? 0;
    if (n > was) rose.push(`${file}: ${was} → ${n} hard-coded colour${n === 1 ? '' : 's'}`);
    else if (n < was) lower.push(file);
  }
  for (const file of Object.keys(baseline)) if (!(file in current)) lower.push(file);
  return { rose, lower };
}

/** For build-tokens --check: true if the counts equal the baseline, false (after saying why) otherwise. */
export function check() {
  const current = countColours();
  const { rose, lower } = compare(readBaseline(), current);
  if (rose.length) {
    console.error('Hard-coded colours added — use a var(--cba-*) role token (scripts/colour-to-token.mjs helps):');
    rose.forEach((r) => console.error(`  ${r}`));
    return false;
  }
  if (lower.length) {
    // Lowering is the point, but the baseline must record it, or a later PR could add colours back
    // up to the old count unnoticed.
    console.error(`Fewer hard-coded colours than design-tokens/colour-baseline.json records in ${lower.length} file(s):`);
    lower.slice(0, 10).forEach((f) => console.error(`  ${f}`));
    console.error('Run `node scripts/colour-ratchet.mjs --update` and commit the baseline.');
    return false;
  }
  console.log(`colour ratchet: ${total(current)} hard-coded colours in ${Object.keys(current).length} files, none added`);
  return true;
}

function main(args) {
  const current = countColours();
  if (args.includes('--update')) {
    let baseline = null;
    try { baseline = readBaseline(); } catch { /* first run: no baseline yet */ }
    const rose = baseline ? compare(baseline, current).rose : [];
    if (rose.length) {
      console.error('Refusing to raise the baseline (it only goes down):');
      rose.forEach((r) => console.error(`  ${r}`));
      return 1;
    }
    writeFileSync(BASELINE, `${JSON.stringify({
      $description: 'Hard-coded colours per file under src/app (restyle phase 3 ratchet). Written by `node scripts/colour-ratchet.mjs --update`; a count may only fall. Phase 4 needs it empty.',
      total: total(current),
      files: current,
    }, null, 2)}\n`);
    console.log(`colour ratchet: baseline written — ${total(current)} in ${Object.keys(current).length} files`);
    return 0;
  }
  Object.entries(current).sort(([, a], [, b]) => b - a).forEach(([f, n]) => console.log(`${String(n).padStart(4)}  ${f}`));
  console.log(`${total(current)} in ${Object.keys(current).length} files`);
  return 0;
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) process.exit(main(process.argv.slice(2)));
