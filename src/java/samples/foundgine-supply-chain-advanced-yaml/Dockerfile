# Advanced Java sample: HTTP / GraphQL / MCP server (AdvancedMcpServer). Build context is src/java:
#   docker build -f samples/foundgine-supply-chain-advanced-yaml/Dockerfile -t foundgine-supplychain-advanced-java:3.5.1 .
FROM maven:3.10.0-eclipse-temurin-27@sha256:a83dca2f65c72ace081f55a63231adbd6d88741caa4fdc68f7d5c9e450d1070c AS build
WORKDIR /workspace
COPY . .
RUN mvn -q -pl samples/foundgine-supply-chain-advanced-yaml -am -DskipTests package \
 && mvn -q -pl samples/foundgine-supply-chain-advanced-yaml dependency:copy-dependencies -DoutputDirectory=/workspace/out/lib

FROM eclipse-temurin:27-jre@sha256:3c6bf5a5c6d9365435904811c1909a6e34a6a10e9244a77443eebc9291d4f0c7
WORKDIR /app
COPY --from=build /workspace/samples/foundgine-supply-chain-advanced-yaml/target/classes ./classes
COPY --from=build /workspace/out/lib ./lib
# Bind to all interfaces so Kubernetes probes and Services can reach the server (the default is localhost).
ENV FOUNDGINE_MCP_HOST=0.0.0.0 FOUNDGINE_MCP_PORT=4783
EXPOSE 4783
ENTRYPOINT ["java","-cp","/app/classes:/app/lib/*","com.foundgine.samples.supplychain.advanced.yaml.mcp.AdvancedMcpServer"]
