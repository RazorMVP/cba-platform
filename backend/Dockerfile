# ── Build stage ──────────────────────────────────────────────────────
FROM maven:3.10.0-eclipse-temurin-27-alpine AS builder
WORKDIR /app

# Cache Maven dependencies layer separately from source
COPY pom.xml .
RUN mvn -f pom.xml dependency:go-offline -q 2>/dev/null || true

COPY src ./src
RUN mvn clean package -DskipTests -q

# ── Runtime stage ─────────────────────────────────────────────────────
FROM eclipse-temurin:21-jre-alpine

WORKDIR /app

# Create non-root user for security, with a FIXED numeric UID/GID (10001): Kubernetes'
# runAsNonRoot can only verify a numeric user (a name is refused at pod start), and the
# k8s manifests set runAsUser/runAsGroup/fsGroup 10001 to match. /app stays root-owned,
# so pre-create the writable upload root (FileSystemStorageProvider's default
# ./uploads/customer-images, used by compose) or the app crashes with AccessDeniedException.
RUN addgroup -S -g 10001 cba && adduser -S -u 10001 -G cba cba \
    && mkdir -p /app/uploads && chown cba:cba /app/uploads

# Copy the fat jar
COPY --from=builder /app/target/*.jar app.jar

# Health check
HEALTHCHECK --interval=30s --timeout=10s --start-period=60s --retries=3 \
    CMD wget -qO- http://localhost:8080/actuator/health || exit 1

USER 10001:10001
EXPOSE 8080

ENTRYPOINT ["java", \
    "-XX:+UseContainerSupport", \
    "-XX:MaxRAMPercentage=75.0", \
    "-Djava.security.egd=file:/dev/./urandom", \
    "-jar", "app.jar"]
