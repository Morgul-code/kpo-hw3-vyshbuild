# syntax=docker/dockerfile:1
FROM eclipse-temurin:25-jdk-noble@sha256:e1a6ad3d4280bd8c0e501c240b51c85534caf2322a2ae9156fc64ed263f3892f AS build
WORKDIR /workspace
COPY . .
RUN --mount=type=cache,target=/root/.gradle,sharing=locked \
    chmod +x gradlew && ./gradlew --no-daemon --console=plain :file-analysis-service:bootJar

FROM eclipse-temurin:25-jre-noble@sha256:22979b66470fe2b26bfe2716793388ddcc131cc6965772f1d0383c8154138fdd
RUN apt-get update && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd --gid 10001 app \
    && useradd --uid 10001 --gid app --no-create-home --shell /usr/sbin/nologin app \
    && mkdir -p /data && chown app:app /data
WORKDIR /app
COPY --from=build /workspace/file-analysis-service/build/libs/*.jar /app/app.jar
USER 10001:10001
EXPOSE 8082
HEALTHCHECK --interval=10s --timeout=4s --start-period=30s --retries=6 \
    CMD curl --fail --silent --show-error --max-time 3 http://127.0.0.1:8082/actuator/health || exit 1
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
