# Build from the repo root so the parent pom is in context:
#   docker build -f stub-server/Dockerfile -t freshslot-stub .
FROM maven:3.9.9-eclipse-temurin-21 AS build
WORKDIR /build
COPY pom.xml .
COPY stub-server/pom.xml stub-server/
# api-tests is not built here (-pl selects only the stub), but Maven's reactor
# scan still parses every module pom listed in the parent, so it must exist.
COPY api-tests/pom.xml api-tests/
COPY stub-server/src stub-server/src
RUN mvn -q -B -ntp -pl stub-server -am -DskipTests package

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /build/stub-server/target/stub-server.jar .
ENV FRESHSLOT_PORT=8081 \
    FRESHSLOT_VERSION=v1 \
    FRESHSLOT_DRIFT=auto
EXPOSE 8081
ENTRYPOINT ["java", "-jar", "stub-server.jar"]
