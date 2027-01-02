# Canonical Advanced sample: the in-memory semantic MCP/intent API (Semantic/Api/Mcp).
# Build context is the repository root (see docker-compose.yml).
FROM mcr.microsoft.com/dotnet/sdk:10.0@sha256:aff8e56307cc2389d1b07d60a2d9512402361d445be6e24630e1edf89ae50bcd AS build
WORKDIR /src
COPY . .
RUN dotnet restore src/csharp/samples/Foundgine.SupplyChain.Advanced.Yaml/Semantic/Api/Mcp/Foundgine.SupplyChain.Advanced.Yaml.Mcp.Api.csproj
RUN dotnet publish src/csharp/samples/Foundgine.SupplyChain.Advanced.Yaml/Semantic/Api/Mcp/Foundgine.SupplyChain.Advanced.Yaml.Mcp.Api.csproj -c Release -o /app/publish --no-restore
FROM mcr.microsoft.com/dotnet/aspnet:10.0@sha256:e4f02c02f087efd118ac2d279306df7ef2c686945dd9e42e53a5666564830cd7
WORKDIR /app
COPY --from=build /app/publish .
ENV ASPNETCORE_URLS=http://+:8080
ENTRYPOINT ["dotnet","Foundgine.SupplyChain.Advanced.Yaml.Mcp.Api.dll"]
