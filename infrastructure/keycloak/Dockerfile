# Keycloak for Kubernetes, pre-built for PostgreSQL (H.1, decision D3a).
#
# The k8s Deployment runs `start --optimized`. On the stock image that ignores build-time options
# such as KC_DB ("build time non-cli properties … will be ignored during run time"): Keycloak keeps
# its built-in H2 driver and rejects the PostgreSQL URL, so it never started. `kc.sh build` bakes
# the database and health endpoints in, so `--optimized` starts with no build step — which also
# means nothing is written under /opt/keycloak at start, as a read-only root filesystem requires.
# Compose keeps the stock image with `start-dev`.
FROM quay.io/keycloak/keycloak:23.0

# Build-time options go to the build only: set again at run time they are just reported as ignored.
RUN /opt/keycloak/bin/kc.sh build --db=postgres --health-enabled=true

# uid 1000 (keycloak), gid 0 — as the stock image; the manifest sets runAsUser 1000.
USER 1000
