// Run with: dotnet run --project src/federation/csharp/Foundgine.Federation.JwtChecks (exit code = number of failures).
using System.Buffers.Text;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using Foundgine.Federation;

var fails = 0;
void Expect(string name, bool ok) { Console.WriteLine((ok ? "PASS " : "FAIL ") + name); if (!ok) fails++; }
string B(byte[] b) => Base64Url.EncodeToString(b);
string B64(string s) => B(Encoding.UTF8.GetBytes(s));
using var rsa = RSA.Create(2048); using var other = RSA.Create(2048);
string Jwks(RSA r, string kid) { var p = r.ExportParameters(false); return JsonSerializer.Serialize(new { keys = new[] { new { kty = "RSA", use = "sig", kid, n = B(p.Modulus!), e = B(p.Exponent!) } } }); }
string Token(RSA r, object payload, string kid = "k1", string alg = "RS256") {
  var h = B64(JsonSerializer.Serialize(new { alg, typ = "JWT", kid })); var pl = B64(JsonSerializer.Serialize(payload));
  var sig = alg == "none" ? "" : B(r.SignData(Encoding.ASCII.GetBytes(h + "." + pl), HashAlgorithmName.SHA256, RSASignaturePadding.Pkcs1));
  return h + "." + pl + "." + sig; }
var now = DateTimeOffset.UtcNow; long T(int s) => now.AddSeconds(s).ToUnixTimeSeconds();
var opts = new JwtCallerOptions { Issuer = "https://idp", Audience = "federation", JwksJson = Jwks(rsa, "k1") };
var r = new JwtCallerClaimsResolver(opts, null, () => now);
object Ok(object? extra = null) => new Dictionary<string, object> { ["iss"] = "https://idp", ["aud"] = "federation", ["exp"] = T(300), ["scope"] = "finance.read crm.read" };
Expect("valid token yields scope claims", r.ResolveClaims(Token(rsa, Ok())).SetEquals(new[] { "finance.read", "crm.read" }));
Expect("aud array + scp array + roles", r.ResolveClaims(Token(rsa, new { iss = "https://idp", aud = new[] { "x", "federation" }, exp = T(60), scp = new[] { "a" }, roles = new[] { "b c" } })).SetEquals(new[] { "a", "b", "c" }));
Expect("null token", r.ResolveClaims(null).Count == 0);
Expect("garbage token", r.ResolveClaims("a.b.c").Count == 0);
Expect("wrong audience", r.ResolveClaims(Token(rsa, new { iss = "https://idp", aud = "other", exp = T(60), scope = "x" })).Count == 0);
Expect("wrong issuer", r.ResolveClaims(Token(rsa, new { iss = "https://evil", aud = "federation", exp = T(60), scope = "x" })).Count == 0);
Expect("expired (beyond skew)", r.ResolveClaims(Token(rsa, new { iss = "https://idp", aud = "federation", exp = T(-120), scope = "x" })).Count == 0);
Expect("expired within skew accepted", r.ResolveClaims(Token(rsa, new { iss = "https://idp", aud = "federation", exp = T(-30), scope = "x" })).Count == 1);
Expect("not yet valid", r.ResolveClaims(Token(rsa, new { iss = "https://idp", aud = "federation", exp = T(600), nbf = T(300), scope = "x" })).Count == 0);
Expect("missing exp", r.ResolveClaims(Token(rsa, new { iss = "https://idp", aud = "federation", scope = "x" })).Count == 0);
Expect("signed by another key", r.ResolveClaims(Token(other, Ok())).Count == 0);
Expect("alg none", r.ResolveClaims(Token(rsa, Ok(), alg: "none")).Count == 0);
Expect("alg HS256 rejected", r.ResolveClaims(Token(rsa, Ok(), alg: "HS256")).Count == 0);
var good = Token(rsa, Ok()); var seg = good.Split('.');
Expect("tampered payload", r.ResolveClaims(seg[0] + "." + B64(JsonSerializer.Serialize(new { iss = "https://idp", aud = "federation", exp = T(300), scope = "admin" })) + "." + seg[2]).Count == 0);
Expect("unknown kid, static JWKS", r.ResolveClaims(Token(rsa, Ok(), kid: "k2")).Count == 0);

// Rotation: JWKS fetched over HTTP, refetched on unknown kid, throttled.
var served = Jwks(rsa, "k1"); var fetches = 0; var t = now;
var handler = new Stub(() => { fetches++; return served; });
var rot = new JwtCallerClaimsResolver(new JwtCallerOptions { Issuer = "https://idp", Audience = "federation", JwksUri = "https://idp/jwks" }, new HttpClient(handler), () => t);
Expect("remote JWKS fetched on first use", rot.ResolveClaims(Token(rsa, Ok())).Count == 2 && fetches == 1);
Expect("known kid served from cache", rot.ResolveClaims(Token(rsa, Ok())).Count == 2 && fetches == 1);
served = Jwks(other, "k2");
Expect("unknown kid inside interval is refused without a fetch", rot.ResolveClaims(Token(other, Ok(), "k2")).Count == 0 && fetches == 1);
t = t.AddSeconds(31);
Expect("rotated key picked up after the interval", rot.ResolveClaims(Token(other, Ok(), "k2")).Count == 2 && fetches == 2);
var down = new JwtCallerClaimsResolver(new JwtCallerOptions { Issuer = "https://idp", Audience = "federation", JwksUri = "https://idp/jwks" }, new HttpClient(new Stub(() => throw new HttpRequestException("down"))), () => now);
Expect("JWKS outage fails closed", down.ResolveClaims(Token(rsa, Ok())).Count == 0);
Expect("options validated", Throws(() => new JwtCallerClaimsResolver(new JwtCallerOptions { Issuer = "i", Audience = "a" })));
// Tenant: taken from the validated token only; a missing, empty or non-string claim means no tenant, never a guessed one.
object WithTenant(string name, object? value) => new Dictionary<string, object?> { ["iss"] = "https://idp", ["aud"] = "federation", ["exp"] = T(300), ["scope"] = "x", [name] = value };
var ctx = r.Resolve(Token(rsa, WithTenant("tenant_id", "acme")));
Expect("tenant read from validated token", ctx.Tenant == "acme" && ctx.Claims.SetEquals(new[] { "x" }));
Expect("ResolveClaims still returns claims alone", r.ResolveClaims(Token(rsa, WithTenant("tenant_id", "acme"))).SetEquals(new[] { "x" }));
foreach (var (label, value) in new (string, object?)[] { ("empty", ""), ("null", null), ("number", 7), ("boolean", true), ("array", new[] { "acme" }), ("object", new { id = "acme" }) })
{
    var c = r.Resolve(Token(rsa, WithTenant("tenant_id", value)));
    Expect($"{label} tenant claim yields no tenant but keeps claims", c.Tenant is null && c.Claims.SetEquals(new[] { "x" }));
}
Expect("absent tenant claim yields no tenant", r.Resolve(Token(rsa, new { iss = "https://idp", aud = "federation", exp = T(300), scope = "x" })).Tenant is null);
var tg = Token(rsa, WithTenant("tenant_id", "acme")).Split('.');
var forgedTenant = r.Resolve(tg[0] + "." + B64(JsonSerializer.Serialize(WithTenant("tenant_id", "victim"))) + "." + tg[2]);
Expect("tampered payload's tenant is never trusted", forgedTenant.Tenant is null && forgedTenant.Claims.Count == 0);
var wrongKey = r.Resolve(Token(other, WithTenant("tenant_id", "victim")));
Expect("tenant from a token signed by another key is never trusted", wrongKey.Tenant is null && wrongKey.Claims.Count == 0);
var expired = r.Resolve(Token(rsa, new { iss = "https://idp", aud = "federation", exp = T(-120), scope = "x", tenant_id = "victim" }));
Expect("tenant from an expired token is never trusted", expired.Tenant is null && expired.Claims.Count == 0);
Expect("null token has no tenant", r.Resolve(null).Tenant is null);
var org = new JwtCallerClaimsResolver(new JwtCallerOptions { Issuer = "https://idp", Audience = "federation", JwksJson = Jwks(rsa, "k1"), TenantClaim = "org" }, null, () => now);
var both = new Dictionary<string, object?> { ["iss"] = "https://idp", ["aud"] = "federation", ["exp"] = T(300), ["scope"] = "x", ["org"] = "acme", ["tenant_id"] = "ignored" };
Expect("tenant claim name is configurable", org.Resolve(Token(rsa, both)).Tenant == "acme");
Expect("default claim name is tenant_id, not org", r.Resolve(Token(rsa, WithTenant("org", "acme"))).Tenant is null);
ICallerClaimsResolver legacy = new ClaimsOnlyResolver();
Expect("a resolver without tenant support fails closed", legacy.Resolve("anything").Tenant is null && legacy.Resolve("anything").Claims.Contains("finance.read"));
return fails;
static bool Throws(Action a) { try { a(); return false; } catch (ArgumentException) { return true; } }
sealed class Stub(Func<string> body) : HttpMessageHandler {
  protected override HttpResponseMessage Send(HttpRequestMessage r, CancellationToken c) => new(System.Net.HttpStatusCode.OK) { Content = new StringContent(body()) };
  protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage r, CancellationToken c) => Task.FromResult(Send(r, c)); }
sealed class ClaimsOnlyResolver : ICallerClaimsResolver { public IReadOnlySet<string> ResolveClaims(string? bearerToken) => new HashSet<string> { "finance.read" }; }
