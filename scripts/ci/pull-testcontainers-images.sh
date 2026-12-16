#!/usr/bin/env bash
# Pull every Testcontainers image a module's tests use, before the tests run, without depending on
# anonymous Docker Hub. Usage: scripts/ci/pull-testcontainers-images.sh <test source dir>...
#
# Why: CI pulls anonymously, and Docker Hub's token service (auth.docker.io) answers the shared
# GitHub runner addresses with "429 Too Many Requests" when they are busy — on #323 for more than
# 7 minutes straight, so retrying Docker Hub alone wasn't enough, and Testcontainers gives up on the
# first refusal (every integration test failed). Docker Hub images are pulled from mirror.gcr.io,
# Google's public cache of Docker Hub (same content and digests, e.g. mailhog v1.0.1
# sha256:8d76a3d4…), and tagged with their Docker Hub name, so the tests find them locally and pull
# nothing (Testcontainers' default pull policy). Docker Hub itself is the fallback; images from
# other registries are pulled from their own registry. Each source is retried with a growing wait.
#
# The list comes from the test code (DockerImageName.parse("…") and PostgreSQLContainer<>("…")),
# so a new container image is covered without editing this script or the workflows.
set -euo pipefail

[ "$#" -gt 0 ] || { echo "usage: $0 <test source dir>..." >&2; exit 2; }

images=$(grep -rhoE '(DockerImageName\.parse|Container<>)\("[^"]+"\)' "$@" \
  | sed -E 's/.*\("([^"]+)"\)/\1/' | sort -u)
[ -n "$images" ] || { echo "no container images found under: $*" >&2; exit 1; }

# pull <ref> <attempts>: 0 = pulled; 1 = still refused; 2 = doesn't exist (no point retrying).
pull() {
  local ref=$1 attempts=$2 out
  for attempt in $(seq 1 "$attempts"); do
    if out=$(docker pull --quiet "$ref" 2>&1); then
      return 0
    fi
    echo "$out" >&2
    if grep -qiE 'manifest unknown|not found|no such image|invalid reference|repository does not exist' <<<"$out"; then
      return 2
    fi
    if [ "$attempt" -lt "$attempts" ]; then
      local wait=$((attempt * attempt * 15))   # 15 s, 60 s, 135 s
      echo "pull of $ref refused (attempt $attempt); retrying in ${wait}s"
      sleep "$wait"
    fi
  done
  return 1
}

for image in $images; do
  first=${image%%/*}
  if [ "$image" != "$first" ] && [[ "$first" == *[.:]* || "$first" == localhost ]]; then
    # Another registry (quay.io/…, ghcr.io/…): pull it from there.
    pull "$image" 4 || { echo "::error::could not pull $image" >&2; exit 1; }
    echo "$image"
    continue
  fi
  [[ "$image" == */* ]] && path=$image || path=library/$image
  if pull "mirror.gcr.io/$path" 3; then
    docker tag "mirror.gcr.io/$path" "$image"
    echo "$image (from mirror.gcr.io)"
    continue
  fi
  echo "mirror.gcr.io has no $image; trying Docker Hub"
  if pull "$image" 4; then
    echo "$image (from Docker Hub)"
    continue
  fi
  echo "::error::could not pull $image from mirror.gcr.io or Docker Hub" >&2
  exit 1
done
