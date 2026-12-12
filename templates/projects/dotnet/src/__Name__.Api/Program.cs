using {{Namespace}}.Api;
using {{Namespace}}.Api.Authorization;
using {{Namespace}}.Definitions;
using Foundgine.Runtime;

var builder = WebApplication.CreateBuilder(args);

// Register the compiled model with an explicit deny-all policy. Do not use AddFoundgine(model): it defaults to allow-all.
var contract = {{Name}}Definitions.Compile();
builder.Services.AddFoundgine(o =>
{
    o.Model = contract.SemanticModel;
    o.AuthorizationPolicy = new DenyAllAuthorizationPolicy();
});

var app = builder.Build();
app.Map{{Name}}Endpoints();
app.Run();

// Lets the test project start the host.
public partial class Program;
