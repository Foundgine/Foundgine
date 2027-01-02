using Foundgine.SupplyChain.Advanced.Yaml.Semantics;
using Foundgine.SupplyChain.Advanced.Yaml.Data;
using Foundgine.SupplyChain.Advanced.Yaml.Intent;
using Foundgine.SupplyChain.Advanced.Yaml.Mutation;
using Foundgine.Extensions.GraphQL.HotChocolate;
using Foundgine.Runtime;
using Foundgine.Providers.Tools.Http;
using Foundgine.Providers.Tools.MCP;
using Foundgine.Core.Abstractions;
using Foundgine.Runtime.Diagnostics;
using Microsoft.AspNetCore.Builder;
using Microsoft.AspNetCore.Http;
using Microsoft.Extensions.DependencyInjection;
using OpenTelemetry;
using OpenTelemetry.Metrics;
using OpenTelemetry.Resources;
using OpenTelemetry.Trace;

var builder = WebApplication.CreateBuilder(args);
// Telemetry: subscribe to Foundgine's traces and metrics (operation and outcome tags only). Set OTEL_EXPORTER_OTLP_ENDPOINT to export.
var telemetry = builder.Services.AddOpenTelemetry().ConfigureResource(r => r.AddService("foundgine-supplychain-advanced"));
telemetry.WithTracing(t => t.AddSource(FoundgineRuntimeDiagnostics.Name).AddAspNetCoreInstrumentation());
telemetry.WithMetrics(m => m.AddMeter(FoundgineRuntimeDiagnostics.Name).AddAspNetCoreInstrumentation());
if (!string.IsNullOrWhiteSpace(builder.Configuration["OTEL_EXPORTER_OTLP_ENDPOINT"]))
    telemetry.UseOtlpExporter();
// Product contract version this host serves: configuration key SupplyChain:ModelVersion (env SupplyChain__ModelVersion), 1 or 2.
// Unset means 1, the contract served before versions existed.
var modelVersion = int.TryParse(builder.Configuration["SupplyChain:ModelVersion"], out var configuredVersion) ? configuredVersion : 1;
builder.Services.AddSingleton(SupplyChainSemanticModel.Build(modelVersion));
// One application-owned intent handler, shared by the REST, GraphQL and MCP protocol adapters.
builder.Services.AddFoundgineIntentHttpPrincipal();
builder.Services.AddSingleton(new SupplyChainIntentService(SupplyChainData.Seed(), modelVersion));
builder.Services.AddSingleton<IFoundgineIntentHandler, SupplyChainIntentHandler>();
// Mutation lifecycle state is application-owned and shared by MCP and GraphQL.
// Replace the in-memory sample dispatcher with a durable implementation in production.
builder.Services.AddSingleton<SupplyChainMutationDispatcher>();
builder.Services.AddGraphQLServer()
    .AddQueryType<FoundgineIntentGraphQLResolver>()
    .AddMutationType<FoundgineMutationGraphQLResolver>();
builder.Services.AddSupplyChainMcp();

var app = builder.Build();
if (app.Environment.IsDevelopment())
    app.UseMiddleware<SupplyChainIntentDemoIdentityMiddleware>();
app.MapSupplyChainMcp();
app.MapFoundgineIntentEndpoints();
app.MapGraphQL("/graphql");
app.MapGet("/health", () => Results.Ok(new { status = "ok" }));
// Readiness is required by the Advanced sample agent and startup scripts.
// This canonical host uses the in-memory intent service, so readiness means
// the host and its registered semantic services have finished starting.
app.MapGet("/health/ready", () => Results.Ok(new { status = "ready" }));
app.Run();


public partial class Program
{
}
