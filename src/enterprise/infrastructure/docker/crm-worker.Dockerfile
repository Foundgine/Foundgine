# Build context: repository root.
FROM mcr.microsoft.com/dotnet/sdk:10.0@sha256:aff8e56307cc2389d1b07d60a2d9512402361d445be6e24630e1edf89ae50bcd AS build
WORKDIR /src
COPY global.json nuget.config ./
COPY crm/Directory.Build.props crm/
COPY crm/src crm/src
RUN dotnet publish crm/src/Crm.Worker/Crm.Worker.csproj -c Release -o /out

FROM mcr.microsoft.com/dotnet/aspnet:10.0@sha256:e4f02c02f087efd118ac2d279306df7ef2c686945dd9e42e53a5666564830cd7
WORKDIR /app
COPY --from=build /out .
ENTRYPOINT ["dotnet", "Crm.Worker.dll"]
