using System.Text;
using Foundgine.Core.Semantic;
using Foundgine.Core.Semantic.Authorization;
using Foundgine.Runtime.Authorization.Generation;
using Foundgine.Core.Semantic.Metadata;
using Foundgine.Core.Semantic.Security.Execution;
using Foundgine.Core.Semantic.Security.Warrants;
using Foundgine.Extensions.GraphQL.HotChocolate;
using Foundgine.Extensions.GraphQL.Http;
using Foundgine.Extensions.Keycloak.Configuration;
using Foundgine.Extensions.Keycloak.Hosting;
using Foundgine.Extensions.Keycloak.Warrants;
using Foundgine.Providers.EntityFrameworkCore;
using Foundgine.Providers.Tools.MCP;
using Foundgine.Runtime;
using Foundgine.Shop;
using Foundgine.Shop.Domain;
using Microsoft.AspNetCore.Authentication.JwtBearer;
using Microsoft.EntityFrameworkCore;
using Microsoft.IdentityModel.Tokens;
using Foundgine.Runtime.Authorization;
using Foundgine.Runtime.Security.Warrants;
using ExecutionContext = Foundgine.Core.Execution.ExecutionContext;

if (GeneratedShopAuthorizationDeclaration.SchemaVersion != AuthorizationDeclarationIr.CurrentSchemaVersion)
    throw new InvalidOperationException("Generated Shop authorization declaration schema version is incompatible.");

var builder = WebApplication.CreateBuilder(args);
var cs = builder.Configuration.GetConnectionString("Shop") ?? "Host=localhost;Port=5433;Database=shop;Username=shop;Password=shop";
var key = builder.Configuration["Jwt:SigningKey"] ?? "dev-only-signing-key-change-me-32bytes!!";

// ---- Authentication: plain JWT bearer (identical block in HotChocolate.Shop) ----
builder.Services.AddAuthentication(JwtBearerDefaults.AuthenticationScheme).AddJwtBearer(o =>
{
    o.MapInboundClaims = false;
    o.TokenValidationParameters = new TokenValidationParameters
    {
        ValidIssuer = "https://auth.local", ValidAudience = "shop-api",
        IssuerSigningKey = new SymmetricSecurityKey(Encoding.UTF8.GetBytes(key)),
        NameClaimType = "sub", RoleClaimType = "role", ClockSkew = TimeSpan.FromSeconds(5)
    };
});
builder.Services.AddAuthorization();
var accessor = new HttpContextAccessor();
builder.Services.AddSingleton<IHttpContextAccessor>(accessor);

// ---- Foundgine: model, EF provider, JWT -> warrant bridge, engine ----
var shopModel = new ShopModel();
var metadata = shopModel.Build();
var semanticModel = metadata.Discover();
// Roles, claims and entities come from Domain/ShopAuthorizationModel.cs. This registers the policy and the
// security context provider; only the host-specific pieces are lambdas.
var authorizationModel = builder.Services.AddGeneratedShopAuthorization(auth => auth
    .Principal(_ => accessor.HttpContext?.User)
    .SecurityContext((sp, caller) => sp.GetRequiredService<IFoundgineWarrantIssuer>()
        // A fresh warrant per call: the runtime consumes each warrant's nonce once.
        .Issue(caller.Subject, caller.Tenant, caller.Roles)));
builder.Services.AddFoundgineEf(metadata, (_, o) => o.UseNpgsql(cs), o => o.UseEngineProvider());

// Warrant role grants are registered from the declared roles.
builder.Services.AddFoundgineKeycloakWarrants(o =>
{
    o.WarrantIssuer = "shop-jwt-bridge"; o.WarrantAudience = "foundgine";
}).UseEphemeralWarrantKey(); // single instance only; use a mounted key / KMS provider when scaling out
builder.Services.AddSingleton<ISecurityWarrantReplayStore, MemorySecurityWarrantReplayStore>();
builder.Services.AddSingleton<ISecurityWarrantRevocationStore, MemorySecurityWarrantRevocationStore>();

builder.Services.AddFoundgine(o =>
{
    o.Model = semanticModel;
    o.ExpectedWarrantIssuer = "shop-jwt-bridge";
});

// What a customer's row-level rule may reference: a validated claim, never protocol input. Shared by every protocol below.
ExecutionContext ShopContext() => authorizationModel.CreateExecutionContext(accessor.HttpContext?.User);

// ---- Protocol 1: GraphQL ----
builder.Services.AddSingleton(semanticModel);
builder.Services.AddScoped(_ => new HotChocolateSemanticAdapter(semanticModel));
builder.Services.AddScoped(sp => new FoundgineGraphQLQueryExecutor(
    sp.GetRequiredService<IFoundgine>(),
    sp.GetRequiredService<HotChocolateSemanticAdapter>(),
    sp.GetRequiredService<ISecurityExecutionContextProvider>(),
    ShopContext));

// ---- Protocol 2 (opt-in, Mcp:Enabled=true): MCP. Same model, same row-level policy, same JWT: no new mapping code. ----
var mcp = builder.Configuration.GetValue<bool>("Mcp:Enabled");
if (mcp)
{
    builder.Services.AddFoundgineMcp(ShopContext);
    builder.Services.AddMcpServer().WithHttpTransport(o => o.Stateless = true).WithTools<FoundgineMcpTools>();
}

var app = builder.Build();
app.UseAuthentication();
app.UseAuthorization();
app.MapFoundgineGraphQL(o => ShopGraphQL.Configure(o, authorizationModel));
if (mcp) app.MapMcp("/mcp").RequireAuthorization();
app.Run();
