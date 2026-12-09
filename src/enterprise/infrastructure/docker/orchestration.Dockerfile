# Build context: Foundgine/src (docker-compose.demo.yml sets it). Java version is pinned in the FROM lines (Java 21); it must match the orchestration module's compiler level (CI uses 21).
FROM maven:3-eclipse-temurin-21@sha256:cb4a3b073836d89b4d9d5589abac7d3d4bf1fc68fb748a8aae5c5b31ae877f9c AS build
WORKDIR /src
COPY enterprise/temporal/workflows/pom.xml enterprise/temporal/workflows/pom.xml
RUN mvn -B -q -f enterprise/temporal/workflows/pom.xml dependency:go-offline
COPY enterprise/temporal/workflows/src enterprise/temporal/workflows/src
COPY enterprise/contracts/semantic enterprise/contracts/semantic
COPY java/foundgine-workflow/src/main/java java/foundgine-workflow/src/main/java
RUN mvn -B -q -f enterprise/temporal/workflows/pom.xml -DskipTests package \
 && mvn -B -q -f enterprise/temporal/workflows/pom.xml dependency:copy-dependencies -DoutputDirectory=target/lib \
 && mkdir /app && cp enterprise/temporal/workflows/target/orchestration-*.jar /app/orchestration.jar && cp -r enterprise/temporal/workflows/target/lib /app/lib

FROM eclipse-temurin:21-jre@sha256:1d044f337c5e542b6b7c9cdb1193fefbf73133365c9c55891e8c03151b3c4ca2
COPY --from=build /app /app
ENTRYPOINT ["java", "-cp", "/app/orchestration.jar:/app/lib/*", "com.enterprise.orchestration.OrchestrationWorker"]
