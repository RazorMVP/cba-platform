// Shared helpers for the restyle phase 3 colour tooling (plan docs/plans/2026-12-16-restyle-phase-3-screens.md):
//   scripts/colour-to-token.mjs  replaces hard-coded colours with var(--cba-*) role tokens
//   scripts/colour-ratchet.mjs   counts hard-coded colours per file; CI fails if a count rises
//
// A colour literal is a hex value (#fff, #f1f5f9, #00000080) or an rgb()/rgba() call. Positions are
// kept exact (comments are blanked, never removed), so an edit can be applied in place.
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

export const WEB = join(dirname(fileURLToPath(import.meta.url)), '..');
export const TOKENS_SCSS = join(WEB, 'src/assets/styles/_tokens.scss');

const HEX = /(?<![&\w])#([0-9a-fA-F]{8}|[0-9a-fA-F]{6}|[0-9a-fA-F]{4}|[0-9a-fA-F]{3})(?![\w-])/g;
const RGB = /\brgba?\(\s*[^()]*\)/g;

/** Canonical form of a colour literal: "r,g,b,a" (a rounded to 3 places), or null if not a plain colour. */
export function normalise(literal) {
  const s = literal.trim().toLowerCase();
  if (s.startsWith('#')) {
    let h = s.slice(1);
    if (!/^[0-9a-f]+$/.test(h) || ![3, 4, 6, 8].includes(h.length)) return null;
    if (h.length <= 4) h = [...h].map((c) => c + c).join('');
    const n = (i) => parseInt(h.slice(i, i + 2), 16);
    const a = h.length === 8 ? n(6) / 255 : 1;
    return `${n(0)},${n(2)},${n(4)},${round(a)}`;
  }
  const m = /^rgba?\((.*)\)$/.exec(s);
  if (!m) return null;
  // rgb(1, 2, 3) · rgba(1, 2, 3, 0.5) · rgb(1 2 3 / 50%)
  const parts = m[1].replace('/', ' ').split(/[\s,]+/).filter(Boolean);
  if (parts.length !== 3 && parts.length !== 4) return null;
  const rgb = parts.slice(0, 3).map(Number);
  if (rgb.some((v) => !Number.isFinite(v) || v < 0 || v > 255)) return null;
  let a = 1;
  if (parts.length === 4) {
    a = parts[3].endsWith('%') ? Number(parts[3].slice(0, -1)) / 100 : Number(parts[3]);
    if (!Number.isFinite(a) || a < 0 || a > 1) return null;
  }
  return `${rgb.join(',')},${round(a)}`;
}
const round = (a) => String(Math.round(a * 1000) / 1000);

/** Every `$name: value;` in _tokens.scss → { tokens: Map(name → value), byValue: Map(canonical → [names]) }. */
export function loadTokens(path = TOKENS_SCSS) {
  const tokens = new Map();
  const byValue = new Map();
  for (const [, name, value] of readFileSync(path, 'utf8').matchAll(/^\$([a-z][a-z0-9-]*):\s*(.+?);/gm)) {
    tokens.set(name, value.trim());
    const canon = normalise(value);
    if (canon && name.startsWith('color-')) byValue.set(canon, [...(byValue.get(canon) ?? []), name]);
  }
  return { tokens, byValue };
}

/**
 * Same length as `text`, with comments blanked to spaces (newlines kept), so offsets still line up.
 * kind: 'scss' (/* *\/ and // comments; quoted strings skipped), 'html' (<!-- --> comments),
 * 'ts' (/* *\/ and // comments; quoted and template strings skipped).
 */
export function blankComments(text, kind) {
  const out = [...text];
  const blank = (from, to) => { for (let k = from; k < to; k++) if (out[k] !== '\n') out[k] = ' '; };
  if (kind === 'html') {
    for (const m of text.matchAll(/<!--[\s\S]*?-->/g)) blank(m.index, m.index + m[0].length);
    return out.join('');
  }
  let i = 0;
  while (i < text.length) {
    const c = text[i];
    if (c === '"' || c === "'" || (c === '`' && kind === 'ts')) {
      let j = i + 1;
      while (j < text.length && text[j] !== c) j += text[j] === '\\' ? 2 : 1;
      i = j + 1;
    } else if (c === '/' && text[i + 1] === '*') {
      const end = text.indexOf('*/', i + 2);
      const stop = end < 0 ? text.length : end + 2;
      blank(i, stop);
      i = stop;
    } else if (c === '/' && text[i + 1] === '/' && (kind === 'ts' || !/[:\w]/.test(text[i - 1] ?? ''))) {
      // SCSS: `//` is a comment unless it is part of a URL (`https://`).
      let j = i;
      while (j < text.length && text[j] !== '\n') j++;
      blank(i, j);
      i = j;
    } else i++;
  }
  return out.join('');
}

/** Colour literals in a piece of text: [{ index, literal }], hex and rgb()/rgba(). */
export function literals(text, offset = 0) {
  const found = [];
  for (const m of text.matchAll(RGB)) found.push({ index: offset + m.index, literal: m[0] });
  for (const m of text.matchAll(HEX)) {
    // A hex inside rgba(#000, .1) (Sass form) belongs to that call, already listed.
    if (found.some((f) => offset + m.index > f.index && offset + m.index < f.index + f.literal.length)) continue;
    found.push({ index: offset + m.index, literal: m[0] });
  }
  return found.sort((a, b) => a.index - b.index);
}

/** Name of the function whose parentheses enclose position `pos` in `value`, or null at depth 0. */
function enclosingFunction(value, pos) {
  let depth = 0;
  for (let k = pos - 1; k >= 0; k--) {
    if (value[k] === ')') depth++;
    else if (value[k] === '(') {
      if (depth === 0) return (/[\w.-]+$/.exec(value.slice(0, k)) ?? [''])[0] || '(';
      depth--;
    }
  }
  return null;
}
// CSS functions a var() can stand in for a colour inside; anything else (darken, mix, rgba(#000,.5),
// a Sass map) is computed at build time and would break with a var(), so those stay for a person.
const CSS_FUNCTIONS = /^(linear-gradient|radial-gradient|conic-gradient|repeating-linear-gradient|repeating-radial-gradient|drop-shadow|color-mix|var)$/;

/**
 * Colours in a stylesheet with their context:
 *   [{ index, literal, prop, selector, inFunction }]
 * prop: the declaration's property (`color`, `border-bottom`, `$sass-var`, `--custom`); selector: the
 * enclosing selectors joined by ' > '; inFunction: the name of a non-CSS function around it, if any.
 */
export function scssColours(text) {
  const src = blankComments(text, 'scss');
  const found = [];
  const stack = [];
  let seg = 0;
  const declaration = (from, to) => {
    const body = src.slice(from, to);
    const m = /^(\s*)([$\w-]+)\s*:(?!:)/.exec(body);
    if (!m) return;
    const valueStart = from + m[0].length;
    const value = src.slice(valueStart, to);
    for (const lit of literals(value, valueStart)) {
      const fn = enclosingFunction(value, lit.index - valueStart);
      found.push({
        ...lit,
        prop: m[2],
        selector: stack.join(' > '),
        inFunction: fn && !CSS_FUNCTIONS.test(fn) ? fn : null,
      });
    }
  };
  for (let i = 0; i < src.length; i++) {
    const c = src[i];
    if (c === '#' && src[i + 1] === '{') {
      // Sass interpolation #{…}: its braces are not blocks.
      let depth = 0;
      for (; i < src.length; i++) {
        if (src[i] === '{') depth++;
        else if (src[i] === '}' && --depth === 0) break;
      }
    } else if (c === '"' || c === "'") {
      let j = i + 1;
      while (j < src.length && src[j] !== c) j += src[j] === '\\' ? 2 : 1;
      i = j;
    } else if (c === '{') {
      stack.push(src.slice(seg, i).trim().replace(/\s+/g, ' '));
      seg = i + 1;
    } else if (c === '}') {
      declaration(seg, i);
      stack.pop();
      seg = i + 1;
    } else if (c === ';') {
      declaration(seg, i);
      seg = i + 1;
    }
  }
  return found;
}

/**
 * Colours in an Angular template, where they are styles: style="…", [style.x]="…", [style]/[ngStyle],
 * and the SVG paint attributes. [{ index, literal, prop, selector }] — selector is the element's tag
 * and class attribute, as a hint.
 */
export function htmlColours(text) {
  const src = blankComments(text, 'html');
  const found = [];
  const ATTR = /(\[?[\w.:-]+\]?)\s*=\s*("([^"]*)"|'([^']*)')/g;
  for (const tag of src.matchAll(/<([a-zA-Z][\w-]*)((?:[^>"']|"[^"]*"|'[^']*')*)>/g)) {
    const attrs = tag[2];
    const attrsStart = tag.index + 1 + tag[1].length;
    const cls = (/\bclass\s*=\s*"([^"]*)"/.exec(attrs) ?? [, ''])[1];
    const hint = `${tag[1]} ${cls}`.trim();
    for (const a of attrs.matchAll(ATTR)) {
      const name = a[1];
      const value = a[3] ?? a[4];
      const valueStart = attrsStart + a.index + a[0].length - a[2].length + 1;
      if (name === 'style') {
        let pos = 0;
        for (const decl of value.split(';')) {
          const m = /^(\s*)([\w-]+)\s*:/.exec(decl);
          if (m) {
            const start = valueStart + pos + m[0].length;
            for (const lit of literals(decl.slice(m[0].length), start)) found.push({ ...lit, prop: m[2], selector: hint });
          }
          pos += decl.length + 1;
        }
      } else if (/^\[style\.[\w-]+(\.\w+)?\]$/.test(name)) {
        const prop = name.slice(7, -1).split('.')[0];
        for (const lit of literals(value, valueStart)) found.push({ ...lit, prop, selector: hint });
      } else if (/^\[(ngStyle|style)\]$/.test(name)) {
        for (const lit of literals(value, valueStart)) found.push({ ...lit, prop: 'ngStyle', selector: hint });
      } else if (/^\[?(attr\.)?(fill|stroke|stop-color|color)\]?$/.test(name)) {
        for (const lit of literals(value, valueStart)) found.push({ ...lit, prop: name.replace(/[[\]]|attr\./g, ''), selector: hint });
      }
    }
  }
  return found;
}

/** Colours inside string literals of a TypeScript file (comments ignored): [{ index, literal }]. */
export function tsColours(text) {
  const src = blankComments(text, 'ts');
  const found = [];
  for (const m of src.matchAll(/'(?:[^'\\\n]|\\.)*'|"(?:[^"\\\n]|\\.)*"|`(?:[^`\\]|\\.)*`/g)) {
    found.push(...literals(m[0], m.index));
  }
  return found;
}

// ── Role choice ──────────────────────────────────────────────────────────────────────────────
// A value can be several tokens (#f1f5f9 = color-divider, color-button-secondary-bg, color-neutral-100).
// v2 gives each role its own value, so the token must match what the colour is FOR, which the CSS
// property and the selector tell us. Tokens bound to one context are offered only when the selector
// shows that context; otherwise a palette or general role token is used.
const CONTEXT_BOUND = [
  [/^color-(shell-|scrollbar-|spinner-)|^color-bg-app$/, /shell|sidebar|topbar|\bnav/],
  [/^color-table-header-bg$/, /\bth\b|thead|header/],
  [/^color-button-secondary-bg$/, /btn|button/],
  [/^color-skeleton-/, /skeleton|\bsk-|shimmer/],
  [/^color-bg-row-hover$/, /:hover/],
  [/^color-bg-input$|^color-input-border$/, /input|select|textarea|field|control/],
  [/^color-text-placeholder$/, /placeholder/],
  [/^color-text-link$/, /(^|[\s>.])a\b|link|href/],
  [/^color-focus-ring$|^color-border-focus$/, /focus/],
  [/^color-border-error$/, /error|invalid|danger/],
  [/^color-overlay/, /backdrop|overlay/],
];
const STATUS = /^color-(success|warning|error|info|amber|indigo)-/;
const NEUTRAL = /^color-(neutral|grey|primary)-/;
const RANKS = {
  text: [/^color-text-/, STATUS, NEUTRAL],
  bg: [/^color-(bg-|table-header-bg|button-secondary-bg|skeleton-|overlay)/, STATUS, NEUTRAL],
  border: [/^color-(divider|input-border|border-)/, STATUS, NEUTRAL],
  shadow: [/^color-(alpha-|divider-faint|overlay|border-default)/, STATUS, NEUTRAL],
};

/** Which kind of colour a property sets: 'text' | 'bg' | 'border' | 'shadow' | null (a person decides). */
export function propClass(prop) {
  if (/^(color|fill|stroke|caret-color|text-decoration-color|-webkit-text-fill-color|column-rule-color)$/.test(prop)) return 'text';
  if (/^(background|background-color|background-image|stop-color)$/.test(prop)) return 'bg';
  if (/^(border|border-.+|outline|outline-color)$/.test(prop)) return 'border';
  if (/^(box-shadow|text-shadow)$/.test(prop)) return 'shadow';
  return null; // custom properties, Sass variables, ngStyle objects, …
}

/**
 * The token for one colour use, or why there is none:
 *   { token } | { reason: 'off-palette' | 'no-role' | 'ambiguous' | 'sass-function', candidates }
 */
export function pickToken(use, byValue) {
  if (use.inFunction) return { reason: 'sass-function', candidates: [] };
  const canon = normalise(use.literal);
  const all = (canon && byValue.get(canon)) || [];
  if (!all.length) return { reason: 'off-palette', candidates: [] };
  const cls = propClass(use.prop);
  if (!cls) return { reason: 'no-role', candidates: all };
  const sel = use.selector ?? '';
  const allowed = all.filter((name) => {
    const bound = CONTEXT_BOUND.find(([re]) => re.test(name));
    return !bound || bound[1].test(sel);
  });
  for (const rank of RANKS[cls]) {
    const group = allowed.filter((n) => rank.test(n));
    if (!group.length) continue;
    // A context-bound token whose context matched is the more specific choice.
    const bound = group.filter((n) => CONTEXT_BOUND.some(([re]) => re.test(n)));
    const choice = bound.length === 1 ? bound : group;
    return choice.length === 1 ? { token: choice[0] } : { reason: 'ambiguous', candidates: choice };
  }
  return { reason: 'no-role', candidates: all };
}

/** Replace var(--cba-x) with token x's value (v1), as the --check proof compares colours. */
export function inlineTokens(css, tokens) {
  return css.replace(/var\(--cba-([a-z0-9-]+)\)/g, (whole, name) => tokens.get(name) ?? whole);
}

/** Every colour literal in `text` rewritten to its canonical rgba(r,g,b,a) form. */
export function canonicalColours(text) {
  return text.replace(/\brgba?\(\s*[^()]*\)|(?<![&\w])#[0-9a-fA-F]{3,8}(?![\w-])/g, (lit) => {
    const c = normalise(lit);
    return c ? `rgba(${c})` : lit;
  });
}
