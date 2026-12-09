FROM mcr.microsoft.com/dotnet/sdk:10.0@sha256:aff8e56307cc2389d1b07d60a2d9512402361d445be6e24630e1edf89ae50bcd AS build

WORKDIR /src

COPY . .

# Restore and publish in the same step. This avoids using stale/incomplete
# assets from a previous restore and lets MSBuild resolve all project references
# from the repository-root build context.
RUN dotnet publish     src/csharp/benchmarks/CoffeeBeanery.Performance/CoffeeBeanery.LoadTest/CoffeeBeanery.LoadTest.csproj     -c Release     -o /app/publish

FROM mcr.microsoft.com/dotnet/runtime:10.0@sha256:521b9fe16b7ddb58d74c6b8c2a9a5cce1c1b75cfa9a76a51086a88362a10f4d8

WORKDIR /app

COPY --from=build /app/publish .

ENTRYPOINT ["dotnet", "CoffeeBeanery.LoadTest.dll"]