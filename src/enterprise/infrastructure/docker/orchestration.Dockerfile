# Build context: Foundgine/src (docker-compose.demo.yml sets it). JAVA_VERSION must match the orchestration module's compiler level (CI uses 21).
ARG JAVA_VERSION=21
FROM maven:3-eclipse-temurin-${JAVA_VERSION} AS build
WORKDIR /src
COPY enterprise/temporal/workflows/pom.xml enterprise/temporal/workflows/pom.xml
RUN mvn -B -q -f enterprise/temporal/workflows/pom.xml dependency:go-offline
COPY enterprise/temporal/workflows/src enterprise/temporal/workflows/src
COPY enterprise/contracts/semantic enterprise/contracts/semantic
COPY java/foundgine-workflow/src/main/java java/foundgine-workflow/src/main/java
RUN mvn -B -q -f enterprise/temporal/workflows/pom.xml -DskipTests package \
 && mvn -B -q -f enterprise/temporal/workflows/pom.xml dependency:copy-dependencies -DoutputDirectory=target/lib \
 && mkdir /app && cp enterprise/temporal/workflows/target/orchestration-*.jar /app/orchestration.jar && cp -r enterprise/temporal/workflows/target/lib /app/lib

FROM eclipse-temurin:${JAVA_VERSION}-jre
COPY --from=build /app /app
ENTRYPOINT ["java", "-cp", "/app/orchestration.jar:/app/lib/*", "com.enterprise.orchestration.OrchestrationWorker"]
