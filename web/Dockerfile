# Back office for self-hosting (Kubernetes / compose). Vercel builds the same app itself; this image is the
# deployment-agnostic copy (H.1 PR B, cont. 107). Build: docker build -t cba-web web/
#
# ── Build stage ── glibc Node: the lockfile carries Rollup's -gnu binaries, not musl (Alpine).
FROM node:22-bookworm-slim AS builder
WORKDIR /app
COPY package.json package-lock.json ./
RUN npm ci --no-audit --no-fund
COPY . .

# Production settings for scripts/generate-env.js (prebuild): sign-in through Keycloak, never the dev bypass.
ARG KEYCLOAK_URL=https://auth.cba.com
ENV NG_APP_AUTH_BYPASS=false \
    NG_APP_KEYCLOAK_URL=${KEYCLOAK_URL} \
    VERCEL_ENV=production
RUN npm run build -- --configuration production

# The CSP must allow the Keycloak origin the app was built for (connect-src): rendered here, at build time —
# nothing is written into /etc/nginx at start, which a read-only root filesystem forbids.
RUN origin=$(node -e "console.log(new URL(process.argv[1]).origin)" "$KEYCLOAK_URL") \
 && sed "s|__KEYCLOAK_ORIGIN__|${origin}|" docker/security-headers.conf > /tmp/security-headers.conf

# ── Runtime stage ── nginx as uid 101 on port 8080 (no root, so no port below 1024).
FROM nginxinc/nginx-unprivileged:1.27-alpine
COPY --from=builder /app/dist/cba-web/browser /usr/share/nginx/html
COPY --from=builder /tmp/security-headers.conf /etc/nginx/snippets/security-headers.conf
COPY docker/nginx.conf /etc/nginx/conf.d/default.conf
EXPOSE 8080
# The base image already runs as nginx (101); said explicitly so scanners and runAsNonRoot can see it.
USER 101:101
HEALTHCHECK --interval=30s --timeout=5s --start-period=10s --retries=3 \
  CMD wget -qO /dev/null http://127.0.0.1:8080/ || exit 1
