FROM maven:3.10.0-eclipse-temurin-27@sha256:a83dca2f65c72ace081f55a63231adbd6d88741caa4fdc68f7d5c9e450d1070c AS build

WORKDIR /workspace

COPY . .

RUN mvn -pl benchmarks/supply-chain/spring-baseline -am -DskipTests package

FROM eclipse-temurin:27-jre@sha256:3c6bf5a5c6d9365435904811c1909a6e34a6a10e9244a77443eebc9291d4f0c7

WORKDIR /app

COPY --from=build /workspace/benchmarks/supply-chain/spring-baseline/target/*.jar app.jar

ENTRYPOINT ["java", "-jar", "/app/app.jar"]