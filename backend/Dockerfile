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

# Create non-root user for security. /app stays root-owned, so pre-create the
# writable upload root (FileSystemStorageProvider's default ./uploads/customer-images)
# or the app crashes at startup with AccessDeniedException.
RUN addgroup -S cba && adduser -S cba -G cba \
    && mkdir -p /app/uploads && chown cba:cba /app/uploads

# Copy the fat jar
COPY --from=builder /app/target/*.jar app.jar

# Health check
HEALTHCHECK --interval=30s --timeout=10s --start-period=60s --retries=3 \
    CMD wget -qO- http://localhost:8080/actuator/health || exit 1

USER cba
EXPOSE 8080

ENTRYPOINT ["java", \
    "-XX:+UseContainerSupport", \
    "-XX:MaxRAMPercentage=75.0", \
    "-Djava.security.egd=file:/dev/./urandom", \
    "-jar", "app.jar"]
