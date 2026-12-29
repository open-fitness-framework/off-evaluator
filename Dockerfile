# syntax=docker/dockerfile:1
# Image of the OFF Evaluator (OVA): runnable JAR built from the sources, runtime Eclipse Temurin 21 JRE.
# Maven runs on the platform of the build machine ($BUILDPLATFORM), never under emulation: the JAR is the
# same for every platform, only the runtime stage is per platform. Base images are pinned by the digest of
# their multi-platform index; Dependabot raises them.
FROM --platform=$BUILDPLATFORM eclipse-temurin:24-jdk@sha256:7493205ffe6caa8074fa8a06a276bb1c5ac41d3dd0fd43a0db66d7f776e80b3e AS build
WORKDIR /src
COPY .mvn/ .mvn/
COPY mvnw pom.xml .java-version LICENSE ./
COPY off-evaluator-core/ off-evaluator-core/
COPY off-evaluator-server/ off-evaluator-server/
COPY off-evaluator-conformance-adapter/ off-evaluator-conformance-adapter/
COPY off-evaluator-e2e/ off-evaluator-e2e/
# .mvn/wgetrc: the wrapper's download of Maven retries on 429 and 5xx (Maven Central rate limit)
RUN --mount=type=cache,target=/root/.m2 \
    WGETRC=/src/.mvn/wgetrc ./mvnw -B -q -DskipTests package \
    && cp off-evaluator-server/target/off-evaluator-server-*-all.jar /ova.jar

FROM eclipse-temurin:24-jre@sha256:8cb2387a28af84cf0db0948d9c67d4480192f4e567027a3963f145d218e8b4f2
ARG GIT_COMMIT=unknown
ARG APP_VERSION=0.0.0
LABEL org.opencontainers.image.title="off-evaluator" \
      org.opencontainers.image.description="OFF Evaluator (OVA): trust policies and fitness decisions of the Open Fitness Framework" \
      org.opencontainers.image.licenses="Apache-2.0" \
      org.opencontainers.image.revision="${GIT_COMMIT}" \
      org.opencontainers.image.version="${APP_VERSION}"
ENV OVA_COMMIT=${GIT_COMMIT} \
    OVA_VERSION=${APP_VERSION}
COPY --from=build /ova.jar /opt/ova/ova.jar
# Non-root; no home directory or volume needed (secrets are mounted read-only files)
USER 10001:10001
EXPOSE 8080
# The heap is sized for a 1 GB container limit. Default command: ova serve; "migrate" runs ova migrate.
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=60", "-XX:+ExitOnOutOfMemoryError", "-jar", "/opt/ova/ova.jar"]
CMD ["serve"]
