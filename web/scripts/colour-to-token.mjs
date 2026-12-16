// Restyle phase 3 colour codemod (plan docs/plans/2026-12-16-restyle-phase-3-screens.md, rule 5).
//
//   node scripts/colour-to-token.mjs <files…>            report: what each colour would become
//   node scripts/colour-to-token.mjs --write <files…>    replace the resolved ones with var(--cba-*)
//   node scripts/colour-to-token.mjs --check [--base <ref>] [files…]
//        prove the changed colours are the same in v1: each file is compared with <ref> (default
//        HEAD; files default to those changed since <ref>). A stylesheet is compiled with Sass both
//        ways; in the new output every var(--cba-x) becomes token x's v1 value, colours are compared
//        in canonical rgba() form, and any difference fails. A template is compared the same way.
//
// Only .scss and .html under src/app are rewritten. A colour is replaced only when exactly one role
// token has its value for that CSS property (scripts/colours.mjs, pickToken); everything else is
// listed for a person: off-palette (no token has the value), ambiguous (several roles fit),
// no-role (custom property, Sass variable, ngStyle), sass-function (inside darken(), mix(), …).
//
// Use it in its own commit: run --write, then --check. Hand changes (off-palette colours moved to
// the nearest token) change v1 on purpose, so they go in a separate commit, reviewed on screenshots.
import { execFileSync } from 'node:child_process';
import { readFileSync, writeFileSync } from 'node:fs';
import { join, relative, resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import * as sass from 'sass';
import { WEB, canonicalColours, htmlColours, inlineTokens, loadTokens, pickToken, scssColours } from './colours.mjs';

const lineOf = (text, index) => text.slice(0, index).split('\n').length;

/**
 * The edits for one file:
 *   { edits: [{ index, length, text, token, literal, line }], open: [{ line, literal, prop, reason, candidates }] }
 */
export function plan(path, text, byValue = loadTokens().byValue) {
  const uses = path.endsWith('.scss') ? scssColours(text) : htmlColours(text);
  const edits = [];
  const open = [];
  for (const use of uses) {
    const r = pickToken(use, byValue);
    const line = lineOf(text, use.index);
    if (r.token) edits.push({ index: use.index, length: use.literal.length, text: `var(--cba-${r.token})`, token: r.token, literal: use.literal, line });
    else open.push({ line, literal: use.literal, prop: use.prop, reason: r.reason, candidates: r.candidates });
  }
  return { edits, open };
}

/** `text` with the edits applied (from the end, so earlier offsets stay valid). */
export function apply(text, edits) {
  let out = text;
  for (const e of [...edits].sort((a, b) => b.index - a.index)) out = out.slice(0, e.index) + e.text + out.slice(e.index + e.length);
  return out;
}

export function compile(text, path) {
  return sass.compileString(text, {
    url: pathToFileURL(path),
    loadPaths: [join(WEB, 'src'), join(WEB, 'node_modules')],
    style: 'expanded',
  }).css;
}

/** Lines that differ between two versions of a file in v1: tokens inlined, colours canonical. */
export function v1Differences(path, before, after, tokens = loadTokens().tokens) {
  const render = (text) => {
    const css = path.endsWith('.scss') ? compile(text, path) : text;
    return canonicalColours(inlineTokens(css, tokens)).split('\n');
  };
  const a = render(before);
  const b = render(after);
  if (a.length !== b.length) return [`line count ${a.length} → ${b.length}`];
  return a.flatMap((line, i) => (line === b[i] ? [] : [`${line.trim()}  →  ${b[i].trim()}`]));
}

function gitShow(ref, path) {
  try {
    return execFileSync('git', ['show', `${ref}:${relative(join(WEB, '..'), path)}`], {
      cwd: join(WEB, '..'), encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'],
    });
  } catch {
    return null; // new in this branch
  }
}

function changedFiles(ref) {
  const out = execFileSync('git', ['diff', '--name-only', '--relative', ref, '--', 'src/app'], { cwd: WEB, encoding: 'utf8' });
  return out.split('\n').filter((f) => /\.(scss|html)$/.test(f)).map((f) => join(WEB, f));
}

function main(argv) {
  const args = [...argv];
  const flag = (name) => { const i = args.indexOf(name); if (i < 0) return false; args.splice(i, 1); return true; };
  const option = (name, fallback) => { const i = args.indexOf(name); if (i < 0) return fallback; return args.splice(i, 2)[1]; };
  const write = flag('--write');
  const check = flag('--check');
  const base = option('--base', 'HEAD');
  const { tokens, byValue } = loadTokens();
  const rel = (p) => relative(WEB, p);

  const files = (args.length ? args.map((f) => resolve(f)) : check ? changedFiles(base) : []).filter((f) => /\.(scss|html)$/.test(f));
  if (!files.length) {
    console.error('usage: colour-to-token.mjs [--write | --check [--base <ref>]] <.scss|.html files…>');
    return check ? 0 : 2;
  }

  if (check) {
    let failed = 0;
    for (const path of files) {
      const before = gitShow(base, path);
      if (before === null) continue;
      let diffs;
      try {
        diffs = v1Differences(path, before, readFileSync(path, 'utf8'), tokens);
      } catch (e) {
        diffs = [`does not compile: ${e.message.split('\n')[0]}`];
      }
      if (diffs.length) {
        failed++;
        console.error(`✗ ${rel(path)} differs from ${base} in v1:`);
        diffs.slice(0, 15).forEach((d) => console.error(`    ${d}`));
        if (diffs.length > 15) console.error(`    … ${diffs.length - 15} more`);
      } else console.log(`✓ ${rel(path)} — same colours in v1 as ${base}`);
    }
    return failed ? 1 : 0;
  }

  let total = 0;
  let left = 0;
  for (const path of files) {
    const text = readFileSync(path, 'utf8');
    const { edits, open } = plan(path, text, byValue);
    total += edits.length;
    left += open.length;
    console.log(`${rel(path)}: ${edits.length} → token, ${open.length} for a person`);
    if (!write) edits.forEach((e) => console.log(`    ${e.line}: ${e.literal} → var(--cba-${e.token})`));
    open.forEach((o) => console.log(`  ? ${o.line}: ${o.prop}: ${o.literal} — ${o.reason}${o.candidates.length ? ` (${o.candidates.join(', ')})` : ''}`));
    if (write && edits.length) writeFileSync(path, apply(text, edits));
  }
  console.log(`${write ? 'replaced' : 'would replace'} ${total}; ${left} left for a person.${write ? ' Next: node scripts/colour-to-token.mjs --check' : ''}`);
  return 0;
}

if (process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url)) process.exit(main(process.argv.slice(2)));
