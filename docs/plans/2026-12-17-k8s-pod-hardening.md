# H.1 — Harden every Kubernetes pod (non-root, read-only root filesystem, no privilege escalation)

> **Status (2026-12-17):** **merged** — A #332 `fb90dbc`, B #333 `04874e3`. Approved (D1a, D2a, D3a, D4a). PR A (hardening, #332, merged `fb90dbc`) and PR B (fep-service + web images, stacked on A) implemented; PR B also fixed the nginx `add_header` trap in all four nginx apps, narrowed web's `/card-svc/` proxy to an allow-list and pinned every action by SHA (commit security reviews). **D3 confirmed:** the stock Keycloak with `--optimized` ignored `KC_DB` and kept H2 — pre-built `cba-keycloak` image added. **The kind boot found more than the plan named, all fixed in PR A:** `enableServiceLinks` (Kubernetes' injected `REDIS_PORT=tcp://…` crashed card-service), card-service without `REDIS_HOST`/`REDIS_PORT`, `FEP_HOST` naming a Service that doesn't exist (`fep-service-tcp`; cont. 106 had set `fep-service`), backend without `ENCRYPTION_KEY`, SMTP pointing at MailHog (not deployed), `:latest` tags (never pushed), deprecated ingress-class annotation. **For PR B:** the nginx add_header trap — partner-portal, docs-site and partner-docs served assets (partner-docs also HTML pages) without their security headers. Accepted LOW findings: UIDs ≤ 10000 and Keycloak's root GID come from the third-party images.

> User: "merge 331, H.1" (H.1 = "pod hardening as its own item, a start-up check per service").

## Context

**What Trivy reports.** The config scan of `infrastructure/k8s` reports 24 HIGH findings, two rules on all 8 workloads:
- KSV-0118: default security context (may run as root);
- KSV-0014: writable root filesystem.

The workloads are backend, card-service, fep-service, keycloak, postgres-main, postgres-card, redis and web. None has a `securityContext`. A process that is compromised or tricked (deserialisation, path traversal, an RCE in a dependency) would run as root, could write anywhere in the image, and could escalate privileges. For a bank's card and ledger services, the pod is the last line of defence.

**Found while mapping (fixed here — no deferrals):**
1. **backend and card-service use a named user with no fixed UID** (`adduser -S cba`, `USER cba`). With `runAsNonRoot`, Kubernetes refuses to start a container whose user it can't verify as numeric. The Dockerfiles need a fixed UID.
2. **fep-service and web have no Dockerfile and no image.** Their Deployments point at `cba-fep-service` / `cba-web`, which have never been built, so these two pods can't start today.
3. **Keycloak's Deployment runs `start --optimized` on the stock `keycloak:23.0` image** with Postgres settings. Compose runs `start-dev`, so the k8s form has never been booted. `--optimized` assumes a prior `kc.sh build` with the same build-time options (db, health); on the stock image that is expected to fail at start. To be confirmed in kind.
4. **backend stores customer images on the container's filesystem** (`app.image.storage: FILE_SYSTEM`, no volume). In k8s, images are lost on every restart, and with the HPA's several pods, a photo uploaded to one pod is missing on the others. With a read-only root filesystem it could only be an `emptyDir`, which is still ephemeral and still per pod.

**Outcome.** Every pod runs non-root with a fixed UID, a read-only root filesystem, no privilege escalation, all capabilities dropped and the `RuntimeDefault` seccomp profile. It writes only to declared volumes. The namespace enforces the Kubernetes **restricted** Pod Security Standard, so a future manifest that drops any of this is rejected at admission. This is proven by booting the real manifests in a local kind cluster.

## Design

### The pattern (every workload)
```yaml
spec:
  template:
    spec:
      automountServiceAccountToken: false      # none of them calls the Kubernetes API
      securityContext:
        runAsNonRoot: true
        runAsUser: <uid>
        runAsGroup: <gid>
        fsGroup: <gid>                          # volumes (PVC, emptyDir) writable by the app
        seccompProfile: { type: RuntimeDefault }
      containers:
        - securityContext:
            allowPrivilegeEscalation: false
            readOnlyRootFilesystem: true
            capabilities: { drop: [ALL] }
          volumeMounts: [ writable paths only, as emptyDir ]
```
- **Namespace:** `pod-security.kubernetes.io/enforce: restricted` plus `audit`/`warn` on `namespace.yaml`.

### Per workload — UID and writable paths (each confirmed by running the image read-only before writing the manifest)
| Workload | Image | UID:GID | emptyDir (besides existing PVCs) |
|---|---|---|---|
| backend | own, Dockerfile → `adduser -u 10001`, `USER 10001` | 10001:10001 | `/tmp` (Tomcat work dir, JVM) |
| card-service | own, same | 10001:10001 | `/tmp` |
| fep-service | **new Dockerfile** (card-service's pattern) | 10001:10001 | `/tmp` |
| web | **new Dockerfile**: `ng build` → `nginxinc/nginx-unprivileged:1.27-alpine` (port 8080), `nginx.conf` sending `vercel.json`'s headers (CSP etc.) and SPA fallback, like `partner-portal/nginx.conf.template` | 101:101 | `/tmp` (pid, caches); Service targetPort → 8080 |
| keycloak | `quay.io/keycloak/keycloak:23.0` (see D3) | 1000:0 | `/opt/keycloak/data` (realm import stays mounted under it), `/tmp` |
| postgres-main / -card | `postgres:16-alpine` (user `postgres` = 70) | 70:70 | `/var/run/postgresql`, `/tmp` (data stays on the PVC) |
| redis | `redis:7-alpine` (user `redis` = 999:1000) | 999:1000 | `/data` (the RDB snapshot `--save 60 1` writes — today inside the container) |

- The UIDs for postgres, redis, keycloak and nginx are read from each image (`docker run --rm <img> id <user>`) before use.

### Customer images in k8s (D2a)
- `backend-config` ConfigMap: `APP_IMAGE_STORAGE: DATABASE`. Spring's relaxed binding maps it to `app.image.storage`, and `@ConditionalOnProperty` then selects `DatabaseStorageProvider`.
- Images are shared by every backend pod and survive restarts, with no new infrastructure. S3 stays the option for large volumes (`docs/integration-runbook.md` §6).
- Compose/dev keep `FILE_SYSTEM`.

### Keycloak (D3a)
- If `start --optimized` fails on the stock image in kind, add `infrastructure/keycloak/Dockerfile`: `FROM quay.io/keycloak/keycloak:23.0` + `RUN kc.sh build --db=postgres --health-enabled=true`.
- Build and push it in CI as `cba-keycloak` (backend-ci's docker job pattern). The Deployment uses it, still `--optimized`. A pre-built server also writes nothing to `/opt/keycloak/lib` at start, which is what read-only needs.
- If it does start, no image is added.

### CI for the new images (PR B)
- `fep-service-ci.yml` and `web-ci.yml` get a Docker build + push job (GHCR `sha-<7>` + `main`, lower-cased owner) and Trivy image scan, mirroring `card-service-ci.yml`'s `docker` job.
- The web job builds with the standard CLI only (skill gate item 5); Vercel stays its deploy target.
- Deploy jobs for these two are not added (backlog 8: no cluster).

## Decisions (recommendation first)
- **D1 — fep-service and web have no image.**
  - **a (recommended): add both in this task as PR B** (Dockerfile + nginx.conf for web + CI build/push), so all 8 pods are proven to start in kind. An image that doesn't exist is the same defect class as the ones above, and the cba skill's gate already requires a Dockerfile for every frontend.
  - b: harden their manifests only (admission passes, start unproven) and leave the images to backlog 8.
- **D2 — customer images in k8s.**
  - **a (recommended): `DATABASE` storage via ConfigMap.** Shared and durable, nothing new to run.
  - b: a ReadWriteMany PVC. Needs a storage class that supports RWX, which isn't decided (backlog 8).
  - c: S3/MinIO. Needs credentials and a bucket.
- **D3 — Keycloak `--optimized`.**
  - **a (recommended): prove it in kind; if it fails, a pre-built `cba-keycloak` image.** It is the read-only-friendly way, and the way Keycloak's own container guide runs production.
  - b: drop `--optimized` and exempt Keycloak from `readOnlyRootFilesystem` (it builds itself at start). Slower start and a weaker pod.
- **D4 — enforcement.**
  - **a (recommended): namespace label `enforce: restricted`.** The cluster rejects a non-compliant pod, which is enforced in the target environment rather than by a scan.
  - b: also make Trivy's k8s config scan blocking in CI. That changes a security gate, your call; not proposed now.

## PRs
- **PR A — hardening.** Namespace PSA labels; securityContext + emptyDirs on all 8 manifests; backend/card-service Dockerfile fixed UID; `APP_IMAGE_STORAGE`; Keycloak fix if needed (Dockerfile + CI job).
- **PR B — images.** fep-service Dockerfile, web Dockerfile + nginx.conf, CI build/push/Trivy jobs. fep/web manifests already hardened in A; their kind start-up proven here.

## Verification
1. **Per image, before writing its manifest:** `docker run --read-only --user <uid>:<gid> --cap-drop ALL --security-opt no-new-privileges --tmpfs <each emptyDir> <image>` → healthy. This is the same constraint set as the pod.
2. **kind cluster** (local, `kind create cluster`; Docker has 8 GB; requests total ~2.4 GB):
   - load locally built images;
   - apply `namespace.yaml` (restricted) → secrets with throwaway generated values (applied from the scratchpad, never committed) → configmaps → all workloads;
   - `kubectl rollout status` for each: all Ready;
   - `kubectl get events` shows no PSA rejections.
3. **Smoke in kind:**
   - backend `/actuator/health` UP;
   - Keycloak `/health/ready`, and the realm imported (token for `cba-backend-service`);
   - postgres-main init created `keycloak_user` (the cont. 106 fail-closed script);
   - a customer image uploaded via one backend pod and read back via another (2 replicas), proving D2;
   - card-service → fep-service TCP echo via the simulator (also proves the cont. 106 `FEP_HOST` fix).
4. **Trivy 0.69.3 config on `infrastructure/k8s`:** KSV-0118 = 0, KSV-0014 = 0, no new HIGH/CRITICAL.
5. **CI:** 8 required checks; backend/card-service images still build (UID change); PR B: the new docker jobs push.
6. **Docs:** CLAUDE.md (k8s section: the pattern, PSA restricted, "add an emptyDir for any new write path"), runbook §9a (image storage, Keycloak image), backlog 8 (images now exist), cba-log cont. 107, `docs/plans/`.

Effort: PR A ≈ half a day; PR B ≈ half a day.
