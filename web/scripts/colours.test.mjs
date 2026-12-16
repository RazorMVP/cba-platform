// Tests for the restyle phase 3 colour tooling: `npm run test:scripts` (node --test, CI: Lint & Test).
import assert from 'node:assert/strict';
import { mkdirSync, mkdtempSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { test } from 'node:test';
import { compare, countColours } from './colour-ratchet.mjs';
import { apply, plan, v1Differences } from './colour-to-token.mjs';
import {
  WEB, blankComments, canonicalColours, htmlColours, inlineTokens, loadTokens, normalise, pickToken, scssColours, tsColours,
} from './colours.mjs';

const { tokens, byValue } = loadTokens();
const pick = (literal, prop, selector = '.x', inFunction = null) => pickToken({ literal, prop, selector, inFunction }, byValue);

test('normalise: hex lengths, case, rgb() forms and alpha', () => {
  assert.equal(normalise('#FFF'), '255,255,255,1');
  assert.equal(normalise('#ffffff'), '255,255,255,1');
  assert.equal(normalise('#00000080'), '0,0,0,0.502');
  assert.equal(normalise('rgb(241, 245, 249)'), '241,245,249,1');
  assert.equal(normalise('rgba(0,0,0,.5)'), '0,0,0,0.5');
  assert.equal(normalise('rgb(0 0 0 / 50%)'), '0,0,0,0.5');
  assert.equal(normalise('#ggg'), null);
  assert.equal(normalise('rgba(0,0,0,2)'), null);
});

test('loadTokens reads every token; byValue lists the colour tokens sharing a value', () => {
  assert.equal(tokens.get('color-divider'), '#f1f5f9');
  assert.deepEqual(byValue.get('241,245,249,1').sort(), ['color-button-secondary-bg', 'color-divider', 'color-neutral-100']);
});

test('pickToken: the property decides the role for one value', () => {
  assert.deepEqual(pick('#f1f5f9', 'border-bottom'), { token: 'color-divider' });
  assert.deepEqual(pick('#f1f5f9', 'background'), { token: 'color-neutral-100' });
  assert.deepEqual(pick('#f1f5f9', 'background', '.btn-filter > &:hover'), { token: 'color-button-secondary-bg' });
  assert.deepEqual(pick('#fff', 'color'), { token: 'color-text-inverse' });
  assert.deepEqual(pick('#fff', 'background'), { token: 'color-bg-card' });
  assert.deepEqual(pick('#dc2626', 'color'), { token: 'color-error-600' });
  assert.deepEqual(pick('#dc2626', 'border-color', '.field--error'), { token: 'color-border-error' });
  assert.deepEqual(pick('#e5e7eb', 'border', '.search-input'), { token: 'color-input-border' });
  assert.deepEqual(pick('#e5e7eb', 'border'), { token: 'color-divider-strong' });
  assert.deepEqual(pick('#f9fafb', 'background', '.data-table > th'), { token: 'color-table-header-bg' });
  assert.deepEqual(pick('#f9fafb', 'background'), { token: 'color-neutral-50' });
});

test('pickToken: context-bound tokens only where the selector shows the context', () => {
  assert.equal(pick('#f0f0f0', 'background').reason, 'no-role');
  assert.deepEqual(pick('#f0f0f0', 'background', '.skeleton-row'), { token: 'color-skeleton-base' });
  assert.equal(pick('#0a1628', 'background').token, 'color-primary-900'); // not the shell token
});

test('pickToken: what it leaves for a person', () => {
  assert.equal(pick('#123456', 'color').reason, 'off-palette');
  assert.equal(pick('#f1f5f9', '--local-bg').reason, 'no-role');
  assert.equal(pick('#f1f5f9', '$sass-var').reason, 'no-role');
  assert.equal(pick('#000', 'background', '.x', 'darken').reason, 'sass-function');
});

test('blankComments keeps offsets and leaves strings and URLs alone', () => {
  const src = "a { color: #fff; } // note #000\n/* #111 */ b { background: url('https://x/#ccc'); }";
  const out = blankComments(src, 'scss');
  assert.equal(out.length, src.length);
  assert.ok(!out.includes('#000') && !out.includes('#111'));
  assert.ok(out.includes("'https://x/#ccc'"));
});

test('scssColours: property, nested selector, interpolation, Sass function', () => {
  const src = [
    '.card {',
    '  border: 1px solid #e5e7eb; // #999 in a comment',
    '  &__title { color: #000314; }',
    '  .icon-#{$name} { fill: #fff; }',
    '  background: darken(#f1f5f9, 5%);',
    '  box-shadow: 0 1px 2px rgba(0, 0, 0, 0.05);',
    '}',
  ].join('\n');
  const uses = scssColours(src).map((u) => [u.literal, u.prop, u.selector, u.inFunction]);
  assert.deepEqual(uses, [
    ['#e5e7eb', 'border', '.card', null],
    ['#000314', 'color', '.card > &__title', null],
    ['#fff', 'fill', '.card > .icon-#{$name}', null],
    ['#f1f5f9', 'background', '.card', 'darken'],
    ['rgba(0, 0, 0, 0.05)', 'box-shadow', '.card', null],
  ]);
});

test('htmlColours: style attributes, style bindings, SVG paint; not template refs or entities', () => {
  const src = [
    '<div class="row" style="color: #dc2626; padding: 4px; background:#fee2e2">',
    '<span [style.color]="ok ? \'#16a34a\' : \'#dc2626\'" #add>&#123;</span>',
    '<circle fill="#888"></circle><!-- <i style="color:#000"> -->',
    '</div>',
  ].join('\n');
  const uses = htmlColours(src).map((u) => [u.literal, u.prop, src.slice(u.index, u.index + u.literal.length)]);
  assert.deepEqual(uses.map(([l, p]) => [l, p]), [
    ['#dc2626', 'color'], ['#fee2e2', 'background'], ['#16a34a', 'color'], ['#dc2626', 'color'], ['#888', 'fill'],
  ]);
  uses.forEach(([literal, , atIndex]) => assert.equal(atIndex, literal)); // offsets point at the literal
});

test('tsColours: colours in string literals, not in comments', () => {
  const src = "const a = ['#3b82f6', 'x']; // '#000'\nconst b = `1px solid ${c} #e5e7eb`;";
  assert.deepEqual(tsColours(src).map((u) => u.literal), ['#3b82f6', '#e5e7eb']);
});

test('plan + apply rewrite only resolved colours; v1Differences proves them identical', () => {
  const path = join(WEB, 'src/app/__colour-test.scss');
  const before = '.a { border: 1px solid #f1f5f9; color: #123456; background: #fff; }\n';
  const { edits, open } = plan(path, before, byValue);
  assert.deepEqual(edits.map((e) => e.token), ['color-divider', 'color-bg-card']);
  assert.deepEqual(open.map((o) => [o.literal, o.reason]), [['#123456', 'off-palette']]);
  const after = apply(before, edits);
  assert.equal(after, '.a { border: 1px solid var(--cba-color-divider); color: #123456; background: var(--cba-color-bg-card); }\n');
  assert.deepEqual(v1Differences(path, before, after, tokens), []);
  const wrong = after.replace('color-divider', 'color-divider-strong');
  assert.equal(v1Differences(path, before, wrong, tokens).length, 1);
});

test('inlineTokens + canonicalColours compare values, not spellings', () => {
  assert.equal(canonicalColours(inlineTokens('a{color:var(--cba-color-text-inverse)}', tokens)), canonicalColours('a{color:#FFF}'));
});

test('ratchet: counts per file; compare finds rises, new files and falls', () => {
  const root = mkdtempSync(join(tmpdir(), 'ratchet-'));
  mkdirSync(join(root, 'f'));
  writeFileSync(join(root, 'f/a.scss'), '.a { color: #fff; border: 1px solid rgba(0,0,0,.1); }');
  writeFileSync(join(root, 'f/a.html'), '<p style="color: #000">#fff is text, not a style</p>');
  writeFileSync(join(root, 'f/a.ts'), "const c = '#111';");
  writeFileSync(join(root, 'f/a.spec.ts'), "const c = '#111';");
  writeFileSync(join(root, 'f/clean.scss'), '.b { color: var(--cba-color-text-primary); }');
  const counts = Object.fromEntries(Object.entries(countColours(root)).map(([k, v]) => [k.split('/').slice(-2).join('/'), v]));
  assert.deepEqual(counts, { 'f/a.html': 1, 'f/a.scss': 2, 'f/a.ts': 1 });

  assert.deepEqual(compare({ a: 2 }, { a: 2 }), { rose: [], lower: [] });
  assert.equal(compare({ a: 2 }, { a: 3 }).rose.length, 1);
  assert.equal(compare({}, { b: 1 }).rose.length, 1);
  assert.deepEqual(compare({ a: 2, b: 1 }, { a: 1 }).lower, ['a', 'b']);
});
