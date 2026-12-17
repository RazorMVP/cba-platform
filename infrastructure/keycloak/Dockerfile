# Keycloak for Kubernetes, pre-built for PostgreSQL (H.1, decision D3a).
#
# The k8s Deployment runs `start --optimized`. On the stock image that ignores build-time options
# such as KC_DB ("build time non-cli properties … will be ignored during run time"): Keycloak keeps
# its built-in H2 driver and rejects the PostgreSQL URL, so it never started. `kc.sh build` bakes
# the database and health endpoints in, so `--optimized` starts with no build step — which also
# means nothing is written under /opt/keycloak at start, as a read-only root filesystem requires.
# Compose keeps the stock image with `start-dev`.
FROM quay.io/keycloak/keycloak:26.8

# Build-time options go to the build only: set again at run time they are just reported as ignored.
RUN /opt/keycloak/bin/kc.sh build --db=postgres --health-enabled=true

# uid 1000 (keycloak), gid 0 — as the stock image; the manifest sets runAsUser 1000.
USER 1000
# No curl/wget in the Keycloak image: bash's /dev/tcp asks /health/ready (enabled by the build above) on the
# configured HTTP port (KC_HTTP_PORT — 8180 in Kubernetes — else Keycloak's default 8080).
HEALTHCHECK --interval=30s --timeout=10s --start-period=90s --retries=3 \
  CMD ["bash", "-c", "exec 3<>/dev/tcp/127.0.0.1/${KC_HTTP_PORT:-8080} && printf 'GET /health/ready HTTP/1.0\\r\\n\\r\\n' >&3 && grep -q UP <&3"]
