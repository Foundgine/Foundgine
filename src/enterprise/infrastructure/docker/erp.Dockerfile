# Build context: repository root. Java version is pinned in the FROM lines (Java 27); it must match <java.version> in erp/pom.xml.
FROM maven:3-eclipse-temurin-27@sha256:6cf6dbf7adbc1b36134edad7a1f0f0b3c1b2426f0ad9d1816e8aced6cee814c8 AS build
WORKDIR /src
COPY erp/pom.xml erp/pom.xml
RUN mvn -B -q -f erp/pom.xml dependency:go-offline
COPY erp/src erp/src
RUN mvn -B -q -f erp/pom.xml -DskipTests package && cp erp/target/erp-*.jar /erp.jar

FROM eclipse-temurin:27-jre@sha256:3c6bf5a5c6d9365435904811c1909a6e34a6a10e9244a77443eebc9291d4f0c7
COPY --from=build /erp.jar /app/erp.jar
EXPOSE 8082
ENTRYPOINT ["java", "-jar", "/app/erp.jar"]
