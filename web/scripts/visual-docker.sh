#!/usr/bin/env bash
# Runs the visual + accessibility suite inside the official Playwright Linux image, the same
# environment CI uses. Screenshots differ between macOS and Linux (fonts, anti-aliasing), so
# baselines must be created and compared here, never on the host.
#
#   npm run e2e:visual:docker            compare against committed baselines (v1 and v2)
#   npm run e2e:visual:update            rewrite screenshot baselines (review the PNG diffs!)
#   UPDATE_A11Y=1 npm run e2e:visual:docker   rewrite the known lists (a11y-known.json for v1,
#                                             a11y-known-v2.json for v2)
#   … -- --project=v1|v2                 one look only (restyle 1d)
#
# node_modules lives in a Docker volume so the host's macOS binaries (esbuild, rollup) are
# never used inside Linux.
#
# Always linux/amd64, the architecture of GitHub's runners: Chromium on arm64 Linux renders
# native <select> text differently, so baselines made on an Apple Silicon Mac without this
# failed in CI. On Apple Silicon this runs under emulation (slower, same pixels).
set -euo pipefail
cd "$(dirname "$0")/.."

PW_VERSION=$(node -p "require('@playwright/test/package.json').version")
IMAGE="mcr.microsoft.com/playwright:v${PW_VERSION}-noble"
PLATFORM="linux/amd64"
EMULATED=0
[[ "$(uname -m)" != "x86_64" ]] && EMULATED=1
ARGS=("$@")
if [[ "${UPDATE_A11Y:-}" == "1" ]]; then
  ARGS+=(--workers=1 e2e/visual/a11y.spec.ts) # one worker writes the whole known list
fi

docker run --rm --ipc=host --platform "$PLATFORM" \
  -e CI=1 -e UPDATE_A11Y="${UPDATE_A11Y:-}" -e VISUAL_EMULATED="$EMULATED" \
  -v "$PWD":/work -v cba-web-visual-node-modules-amd64:/work/node_modules -w /work \
  "$IMAGE" bash -c 'npm ci --no-audit --no-fund >/dev/null && npx playwright test -c playwright.visual.config.ts "$@"' -- ${ARGS[@]+"${ARGS[@]}"}
