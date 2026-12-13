using System.Buffers.Text;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;

namespace Foundgine.Federation;

/// <summary>Validation settings for <see cref="JwtCallerClaimsResolver"/>.</summary>
public sealed class JwtCallerOptions
{
    /// <summary>Required <c>iss</c> value.</summary>
    public string Issuer { get; set; } = "";

    /// <summary>Required <c>aud</c> value (the token may carry several audiences).</summary>
    public string Audience { get; set; } = "";

    /// <summary>JWKS document fetched over HTTP(S). Refreshed when a token names an unknown <c>kid</c>.</summary>
    public string? JwksUri { get; set; }

    /// <summary>Static JWKS document. Used instead of <see cref="JwksUri"/> when set (tests, air-gapped hosts).</summary>
    public string? JwksJson { get; set; }

    /// <summary>Claim carrying the caller's tenant. A token without it can be validated but reads no tenant's data.</summary>
    public string TenantClaim { get; set; } = "tenant_id";

    public TimeSpan ClockSkew { get; set; } = TimeSpan.FromMinutes(1);

    /// <summary>Minimum time between JWKS fetches triggered by unknown key ids.</summary>
    public TimeSpan MinimumRefreshInterval { get; set; } = TimeSpan.FromSeconds(30);
}

/// <summary>
/// Domain-boundary claims resolver for real identity providers. It verifies an RS256 JWT (signature, issuer,
/// audience, expiry, not-before) against the IdP's JWKS and returns the claims in <c>scope</c>, <c>scp</c> and
/// <c>roles</c>. Any failure returns an empty claim set, so the domain refuses the call. Depends only on the BCL.
/// </summary>
public sealed class JwtCallerClaimsResolver : ICallerClaimsResolver
{
    private readonly JwtCallerOptions options;
    private readonly HttpClient? http;
    private readonly Func<DateTimeOffset> clock;
    private readonly object gate = new();
    private Dictionary<string, RSAParameters> keys = new(StringComparer.Ordinal);
    private DateTimeOffset lastFetch = DateTimeOffset.MinValue;

    public JwtCallerClaimsResolver(JwtCallerOptions options, HttpClient? http = null, Func<DateTimeOffset>? clock = null)
    {
        ArgumentNullException.ThrowIfNull(options);
        if (string.IsNullOrWhiteSpace(options.Issuer)) throw new ArgumentException("Issuer is required.", nameof(options));
        if (string.IsNullOrWhiteSpace(options.Audience)) throw new ArgumentException("Audience is required.", nameof(options));
        if (string.IsNullOrWhiteSpace(options.JwksJson) && string.IsNullOrWhiteSpace(options.JwksUri))
            throw new ArgumentException("JwksJson or JwksUri is required.", nameof(options));
        this.options = options;
        this.http = http ?? (string.IsNullOrWhiteSpace(options.JwksJson) ? new HttpClient { Timeout = TimeSpan.FromSeconds(10) } : null);
        this.clock = clock ?? (() => DateTimeOffset.UtcNow);
        if (!string.IsNullOrWhiteSpace(options.JwksJson)) keys = ParseJwks(options.JwksJson);
    }

    public IReadOnlySet<string> ResolveClaims(string? bearerToken) => Resolve(bearerToken).Claims;

    public CallerContext Resolve(string? bearerToken)
    {
        var empty = new CallerContext(null, new HashSet<string>(StringComparer.Ordinal));
        try { return Validate(bearerToken) ?? empty; }
        catch (Exception e) when (e is FormatException or JsonException or CryptographicException or InvalidOperationException
                                      or KeyNotFoundException or HttpRequestException or TaskCanceledException or ArgumentException)
        { return empty; }
    }

    private CallerContext? Validate(string? token)
    {
        if (string.IsNullOrWhiteSpace(token)) return null;
        var parts = token.Split('.');
        if (parts.Length != 3) return null;

        using var header = JsonDocument.Parse(Base64Url.DecodeFromChars(parts[0]));
        // Only RS256 is accepted: never "none", never an HMAC keyed with the public key.
        if (header.RootElement.ValueKind != JsonValueKind.Object ||
            !header.RootElement.TryGetProperty("alg", out var alg) || alg.GetString() != "RS256") return null;
        var kid = header.RootElement.TryGetProperty("kid", out var k) ? k.GetString() : null;

        var key = FindKey(kid);
        if (key is null) return null;
        using (var rsa = RSA.Create())
        {
            rsa.ImportParameters(key.Value);
            var signed = Encoding.ASCII.GetBytes(parts[0] + "." + parts[1]);
            if (!rsa.VerifyData(signed, Base64Url.DecodeFromChars(parts[2]), HashAlgorithmName.SHA256, RSASignaturePadding.Pkcs1)) return null;
        }

        using var payload = JsonDocument.Parse(Base64Url.DecodeFromChars(parts[1]));
        var root = payload.RootElement;
        if (root.ValueKind != JsonValueKind.Object) return null;
        if (!root.TryGetProperty("iss", out var iss) || iss.GetString() != options.Issuer) return null;
        if (!HasAudience(root)) return null;

        var now = clock();
        if (!root.TryGetProperty("exp", out var exp) || exp.ValueKind != JsonValueKind.Number) return null;
        if (DateTimeOffset.FromUnixTimeSeconds(exp.GetInt64()) + options.ClockSkew <= now) return null;
        if (root.TryGetProperty("nbf", out var nbf) && nbf.ValueKind == JsonValueKind.Number &&
            DateTimeOffset.FromUnixTimeSeconds(nbf.GetInt64()) - options.ClockSkew > now) return null;

        var claims = new HashSet<string>(StringComparer.Ordinal);
        foreach (var name in new[] { "scope", "scp", "roles" })
        {
            if (!root.TryGetProperty(name, out var value)) continue;
            if (value.ValueKind == JsonValueKind.String)
                foreach (var c in value.GetString()!.Split(' ', StringSplitOptions.RemoveEmptyEntries)) claims.Add(c);
            else if (value.ValueKind == JsonValueKind.Array)
                foreach (var item in value.EnumerateArray())
                    if (item.ValueKind == JsonValueKind.String)
                        foreach (var c in item.GetString()!.Split(' ', StringSplitOptions.RemoveEmptyEntries)) claims.Add(c);
        }
        var tenant = root.TryGetProperty(options.TenantClaim, out var tc) && tc.ValueKind == JsonValueKind.String && tc.GetString() is { Length: > 0 } tv ? tv : null;
        return new CallerContext(tenant, claims);
    }

    private bool HasAudience(JsonElement root)
    {
        if (!root.TryGetProperty("aud", out var aud)) return false;
        return aud.ValueKind switch
        {
            JsonValueKind.String => aud.GetString() == options.Audience,
            JsonValueKind.Array => aud.EnumerateArray().Any(a => a.ValueKind == JsonValueKind.String && a.GetString() == options.Audience),
            _ => false
        };
    }

    private RSAParameters? FindKey(string? kid)
    {
        lock (gate)
        {
            if (Lookup(kid) is { } known) return known;
            // Unknown key id: the IdP may have rotated. Refetch, but never more often than the minimum interval.
            if (http is null || string.IsNullOrWhiteSpace(options.JwksUri)) return null;
            var now = clock();
            if (now - lastFetch < options.MinimumRefreshInterval) return null;
            lastFetch = now;
            using var request = new HttpRequestMessage(HttpMethod.Get, options.JwksUri);
            using var response = http.Send(request);
            response.EnsureSuccessStatusCode();
            keys = ParseJwks(response.Content.ReadAsStringAsync().GetAwaiter().GetResult());
            return Lookup(kid);
        }
    }

    // A token without a kid is accepted only when the JWKS holds exactly one signing key.
    private RSAParameters? Lookup(string? kid) =>
        kid is not null ? (keys.TryGetValue(kid, out var p) ? p : null)
        : keys.Count == 1 ? keys.Values.First() : null;

    private static Dictionary<string, RSAParameters> ParseJwks(string json)
    {
        var result = new Dictionary<string, RSAParameters>(StringComparer.Ordinal);
        using var doc = JsonDocument.Parse(json);
        if (!doc.RootElement.TryGetProperty("keys", out var list) || list.ValueKind != JsonValueKind.Array) return result;
        var index = 0;
        foreach (var jwk in list.EnumerateArray())
        {
            index++;
            if (!jwk.TryGetProperty("kty", out var kty) || kty.GetString() != "RSA") continue;
            if (jwk.TryGetProperty("use", out var use) && use.GetString() is { } u && u != "sig") continue;
            if (!jwk.TryGetProperty("n", out var n) || !jwk.TryGetProperty("e", out var e)) continue;
            var kid = jwk.TryGetProperty("kid", out var k) ? k.GetString() ?? "" : "#" + index;
            result[kid] = new RSAParameters { Modulus = Base64Url.DecodeFromChars(n.GetString()!), Exponent = Base64Url.DecodeFromChars(e.GetString()!) };
        }
        return result;
    }
}
