# Design tokens — source of truth

The back office's colours, type, spacing, radii, shadows, sizes, breakpoints, motion and
z-index live here, in [DTCG](https://www.designtokens.org/) format (`$value`, `$type`,
`$description`, aliases as `{group.token}`). One file per category.

`src/assets/styles/_tokens.scss` is **generated** from these files by
[Style Dictionary](https://styledictionary.com/) (`scripts/build-tokens.mjs`) and committed.
From it, `_css-variables.scss` emits every token at runtime as `--cba-<name>` (breakpoints excepted).

## Changing a token

1. Edit the JSON (the token's key is its name everywhere: `color-primary-800` → `$color-primary-800`
   and `var(--cba-color-primary-800)`).
2. `npm run tokens` — rewrites `_tokens.scss`.
3. Commit both. CI's **Design tokens up to date** step (`npm run tokens:check`) fails when they differ.
4. A changed value is a visual change: update the screenshot baselines in Docker
   (`npm run e2e:visual:update`) and review every PNG.

## Rules

- **Values are CSS strings** (`"#1e2833"`, `"12px"`, `"100ms ease-out"`, shadow lists) and pass
  through unchanged — no Style Dictionary value transforms. DTCG 2025.10's object forms (colour
  `colorSpace`/`components`, dimension `value`/`unit`) can come later if a tool needs them.
- **Keys are unique across all files** (the generated name is the key alone, not the path).
- **File order is output order** (`SOURCES` in the build script): the `--cba-*` variables in `:root`
  follow it, so reordering changes the stylesheet's bytes. Add new tokens where they belong.
- Aliases stay aliases here; the generated SCSS holds the resolved value.
- A design export (Stitch DESIGN.md, Figma variables) should be converted into these files, not
  into the SCSS.
