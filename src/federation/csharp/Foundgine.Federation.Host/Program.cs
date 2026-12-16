using Foundgine.Extensions.Temporal.Configuration;
using Foundgine.Extensions.Temporal.Hosting;
using Foundgine.Federation;
using Foundgine.Federation.Host;
using Foundgine.Federation.Temporal;
using Microsoft.AspNetCore.Authentication;
using Microsoft.AspNetCore.Authentication.JwtBearer;

// Usage: api|worker [--Federation:Definitions=<dir>] [--Temporal:Address=host:port]
var role = args.FirstOrDefault();
if (role is not ("api" or "worker"))
{
    Console.Error.WriteLine("usage: api|worker [--Federation:Definitions=<dir>] [--Temporal:Address=host:port]");
    return 2;
}

var builder = WebApplication.CreateBuilder(args[1..]);
var configuration = builder.Configuration;
var federation = FederationDefinitions.Load(configuration["Federation:Definitions"] ?? "codegen/input/Customer360/definitions");
var endpoints = federation.Domains
    .Select(domain => (IDomainEndpoint)new HttpDomainEndpoint(domain.Name, new Uri(domain.Endpoint)))
    .ToArray();
Action<FoundgineTemporalOptions> temporal = options =>
{
    configuration.GetSection("Temporal").Bind(options);
    if (string.IsNullOrWhiteSpace(configuration["Temporal:TaskQueue"])) options.TaskQueue = "customer360";
};

// Development identities and static tokens exist only when the host says it is a development host.
var development = builder.Environment.IsDevelopment() && configuration.GetValue<bool>("Federation:UseDevelopmentIdentities");

if (role == "worker")
{
    if (development)
    {
        var caller = federation.CallerByName(configuration["Federation:DevelopmentCaller"] ?? "analyst")
            ?? throw new InvalidOperationException("dev-callers.yaml has no 'analyst' caller (or set Federation:DevelopmentCaller).");
        builder.Services.AddSingleton<IFederationDomainCredentialProvider>(new DevelopmentDomainCredentialProvider(caller.Token));
    }
    else
    {
        var credentials = configuration.GetSection("Federation:ClientCredentials").Get<ClientCredentialsOptions>()
            ?? throw new InvalidOperationException("Federation:ClientCredentials is required outside development.");
        builder.Services.AddSingleton<IFederationDomainCredentialProvider>(
            new ClientCredentialsDomainCredentialProvider(credentials, new HttpClient { Timeout = TimeSpan.FromSeconds(15) }));
    }
    builder.Services.AddFoundgineTemporalWorker(temporal)
        .UseSecurityContextFactory<NoLocalAuthoritySecurityContextFactory>()
        .AddFederatedDomainCapabilityExecution(federation, endpoints);
    var worker = builder.Build();
    await worker.RunAsync();
    return 0;
}

var accessor = new HttpContextAccessor();
builder.Services.AddSingleton<IHttpContextAccessor>(accessor);
builder.Services.AddAuthorization();
if (development)
{
    builder.Services.AddAuthentication(DevelopmentCallerAuthenticationHandler.SchemeName)
        .AddScheme<AuthenticationSchemeOptions, DevelopmentCallerAuthenticationHandler>(
            DevelopmentCallerAuthenticationHandler.SchemeName, null);
}
else
{
    var authority = configuration["Authentication:Authority"]
        ?? throw new InvalidOperationException("Authentication:Authority is required outside development.");
    var audience = configuration["Authentication:Audience"]
        ?? throw new InvalidOperationException("Authentication:Audience is required outside development.");
    builder.Services.AddAuthentication(JwtBearerDefaults.AuthenticationScheme).AddJwtBearer(options =>
    {
        options.Authority = authority;
        options.Audience = audience;
        options.MapInboundClaims = false;
    });
}
builder.Services.AddFoundgineTemporal(temporal)
    .AddFederatedIntentSubmission(federation, endpoints, new PrincipalCallerClaimsResolver(accessor));

var app = builder.Build();
app.UseAuthentication();
app.UseAuthorization();
app.MapFederatedIntentSubmission(tenantClaimType: "tenant_id", initiatorClaimType: "sub");
app.MapFederatedWorkflowStatus();
app.MapFederatedWorkflowLoad(tenantClaimType: "tenant_id");
await app.RunAsync();
return 0;
