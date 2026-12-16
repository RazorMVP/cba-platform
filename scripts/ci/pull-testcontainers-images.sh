#!/usr/bin/env bash
# Pull every Testcontainers image a module's tests use, before the tests run, retrying with a
# growing wait. Usage: scripts/ci/pull-testcontainers-images.sh <test source dir>...
#
# Why: CI pulls from Docker Hub anonymously, and its token endpoint answers the shared GitHub
# runner addresses with "429 Too Many Requests" when they are busy (#323: postgres, mailhog and
# s3mock all failed at once, failing every integration test). Testcontainers gives up on the
# first refusal; a pull that waits and retries usually gets through, and Testcontainers then
# finds the image locally and pulls nothing (default pull policy).
#
# The list comes from the test code (DockerImageName.parse("…") and PostgreSQLContainer<>("…")),
# so a new container image is covered without editing this script or the workflows.
set -euo pipefail

[ "$#" -gt 0 ] || { echo "usage: $0 <test source dir>..." >&2; exit 2; }

images=$(grep -rhoE '(DockerImageName\.parse|Container<>)\("[^"]+"\)' "$@" \
  | sed -E 's/.*\("([^"]+)"\)/\1/' | sort -u)
[ -n "$images" ] || { echo "no container images found under: $*" >&2; exit 1; }

for image in $images; do
  for attempt in 1 2 3 4 5; do
    if out=$(docker pull --quiet "$image" 2>&1); then
      echo "$out"
      break
    fi
    echo "$out" >&2
    # A wrong name or tag won't appear by waiting: fail now. Only refusals (429, 5xx, timeouts) retry.
    if grep -qiE 'manifest unknown|not found|no such image|invalid reference' <<<"$out"; then
      echo "::error::$image does not exist (or not for this platform)" >&2
      exit 1
    fi
    if [ "$attempt" -eq 5 ]; then
      echo "::error::could not pull $image after 5 attempts" >&2
      exit 1
    fi
    wait=$((attempt * attempt * 15))   # 15 s, 60 s, 135 s, 240 s
    echo "pull of $image refused (attempt $attempt); retrying in ${wait}s"
    sleep "$wait"
  done
done
