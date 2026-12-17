# ── Build stage ──────────────────────────────────────────────────────
FROM maven:3.10.0-eclipse-temurin-27-alpine AS builder
WORKDIR /app

COPY pom.xml .
RUN mvn -f pom.xml dependency:go-offline -q 2>/dev/null || true

COPY src ./src
RUN mvn clean package -DskipTests -q

# ── Runtime stage ─────────────────────────────────────────────────────
FROM eclipse-temurin:21-jre-alpine

WORKDIR /app

# Fixed numeric UID/GID 10001: Kubernetes' runAsNonRoot can only verify a numeric user,
# and the k8s manifest sets runAsUser/runAsGroup/fsGroup 10001 to match. Writes only to /tmp.
RUN addgroup -S -g 10001 cba && adduser -S -u 10001 -G cba cba

COPY --from=builder /app/target/*.jar app.jar

HEALTHCHECK --interval=30s --timeout=10s --start-period=60s --retries=3 \
    CMD wget -qO- http://localhost:8082/actuator/health || exit 1

USER 10001:10001
# 8082: health and config (HTTP); 8583: ISO 8583 over TCP (terminals, schemes)
EXPOSE 8082 8583

ENTRYPOINT ["java", \
    "-XX:+UseContainerSupport", \
    "-XX:MaxRAMPercentage=75.0", \
    "-Djava.security.egd=file:/dev/./urandom", \
    "-jar", "app.jar"]
