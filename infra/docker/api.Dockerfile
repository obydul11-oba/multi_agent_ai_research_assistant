# Core API (Spring Boot, Java 25). Build context: the repository root.
#   docker build -f infra/docker/api.Dockerfile -t rw-api .
# Pin base images by digest in a real deployment (Ch.30.3); the tags here are the reviewed versions.
FROM maven:3.10.0-eclipse-temurin-27 AS build
WORKDIR /src
COPY backend/api/pom.xml backend/api/pom.xml
RUN mvn -B -q -f backend/api/pom.xml dependency:go-offline || true
COPY contracts contracts
COPY db db
COPY backend/api backend/api
RUN mvn -B -q -f backend/api/pom.xml -DskipTests package \
 && cp backend/api/target/api-*.jar /src/app.jar

FROM eclipse-temurin:25-jre
RUN groupadd --system app && useradd --system --gid app --home /app app \
 && apt-get update && apt-get install -y --no-install-recommends curl && rm -rf /var/lib/apt/lists/*
WORKDIR /app
COPY --from=build /src/app.jar /app/app.jar
COPY infra/docker/secrets-entrypoint.sh /usr/local/bin/secrets-entrypoint
USER app
ENV SPRING_PROFILES_ACTIVE=prod JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError"
EXPOSE 8080 8081
# Ch.26.3 liveness: the process answers (never a dependency); readiness is /actuator/health/readiness.
HEALTHCHECK --interval=15s --timeout=3s --start-period=90s --retries=4 \
  CMD curl -fsS http://127.0.0.1:8081/actuator/health/liveness || exit 1
ENTRYPOINT ["secrets-entrypoint"]
CMD ["java", "-jar", "/app/app.jar"]
