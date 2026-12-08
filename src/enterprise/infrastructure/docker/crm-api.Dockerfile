# Build context: repository root (Foundgine packages restore from nuget.org).
FROM mcr.microsoft.com/dotnet/sdk:10.0 AS build
WORKDIR /src
COPY global.json nuget.config ./
COPY crm/Directory.Build.props crm/
COPY crm/src crm/src
RUN dotnet publish crm/src/Crm.Api/Crm.Api.csproj -c Release -o /out

FROM mcr.microsoft.com/dotnet/aspnet:10.0
WORKDIR /app
COPY --from=build /out .
ENV ASPNETCORE_URLS=http://+:5000
EXPOSE 5000
ENTRYPOINT ["dotnet", "Crm.Api.dll"]
