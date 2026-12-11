using System.Collections.Concurrent;
using System.Net.Http.Json;
using System.Text.Json.Serialization;
using Foundgine.Federation.Temporal;

namespace Foundgine.Federation.Host;

/// <summary>Settings for the OAuth 2.0 client-credentials grant the worker uses to call domain APIs.</summary>
public sealed class ClientCredentialsOptions
{
    public string TokenEndpoint { get; set; } = "";
    public string ClientId { get; set; } = "";

    /// <summary>Supply through the environment or a secret store; never commit it.</summary>
    public string ClientSecret { get; set; } = "";

    /// <summary>Domain name to the scope that limits a token to that domain.</summary>
    public Dictionary<string, string> Scopes { get; set; } = new(StringComparer.OrdinalIgnoreCase);
}

/// <summary>
/// Issues short-lived, domain-scoped service tokens. A token is cached per domain until shortly before it expires.
/// The identity is the worker's, not the user's: the user's claims are checked at submission by the API.
/// </summary>
public sealed class ClientCredentialsDomainCredentialProvider : IFederationDomainCredentialProvider
{
    private static readonly TimeSpan ExpiryMargin = TimeSpan.FromSeconds(30);
    private readonly ClientCredentialsOptions _options;
    private readonly HttpClient _client;
    private readonly TimeProvider _time;
    private readonly ConcurrentDictionary<string, (string Token, DateTimeOffset UseUntil)> _cache = new(StringComparer.OrdinalIgnoreCase);

    public ClientCredentialsDomainCredentialProvider(ClientCredentialsOptions options, HttpClient client, TimeProvider? time = null)
    {
        ArgumentNullException.ThrowIfNull(options);
        ArgumentNullException.ThrowIfNull(client);
        ArgumentException.ThrowIfNullOrWhiteSpace(options.ClientId);
        ArgumentException.ThrowIfNullOrWhiteSpace(options.ClientSecret);
        if (!Uri.TryCreate(options.TokenEndpoint, UriKind.Absolute, out var endpoint) ||
            (endpoint.Scheme != Uri.UriSchemeHttps && !(endpoint.Scheme == Uri.UriSchemeHttp && endpoint.IsLoopback)))
            throw new ArgumentException("TokenEndpoint must be an HTTPS URL (HTTP is accepted for loopback only).", nameof(options));
        _options = options;
        _client = client;
        _time = time ?? TimeProvider.System;
    }

    public async ValueTask<string> GetBearerTokenAsync(string domain, string tenantId, string initiator,
        CancellationToken cancellationToken = default)
    {
        if (!_options.Scopes.TryGetValue(domain, out var scope) || string.IsNullOrWhiteSpace(scope))
            throw new InvalidOperationException($"No token scope is configured for federation domain '{domain}'.");
        if (_cache.TryGetValue(domain, out var cached) && _time.GetUtcNow() < cached.UseUntil)
            return cached.Token;

        using var content = new FormUrlEncodedContent(new Dictionary<string, string>
        {
            ["grant_type"] = "client_credentials",
            ["client_id"] = _options.ClientId,
            ["client_secret"] = _options.ClientSecret,
            ["scope"] = scope,
        });
        var requestedAt = _time.GetUtcNow();
        using var response = await _client.PostAsync(_options.TokenEndpoint, content, cancellationToken).ConfigureAwait(false);
        response.EnsureSuccessStatusCode();
        var token = await response.Content.ReadFromJsonAsync<TokenResponse>(cancellationToken).ConfigureAwait(false);
        if (string.IsNullOrWhiteSpace(token?.AccessToken))
            throw new InvalidOperationException($"The token endpoint returned no access token for domain '{domain}'.");

        var useUntil = requestedAt + TimeSpan.FromSeconds(token.ExpiresIn) - ExpiryMargin;
        if (useUntil > requestedAt) _cache[domain] = (token.AccessToken, useUntil);
        return token.AccessToken;
    }

    private sealed record TokenResponse(
        [property: JsonPropertyName("access_token")] string AccessToken,
        [property: JsonPropertyName("expires_in")] int ExpiresIn);
}

/// <summary>DEVELOPMENT ONLY. Hands the worker a static token from <c>dev-callers.yaml</c>.</summary>
public sealed class DevelopmentDomainCredentialProvider(string token) : IFederationDomainCredentialProvider
{
    public ValueTask<string> GetBearerTokenAsync(string domain, string tenantId, string initiator,
        CancellationToken cancellationToken = default) => ValueTask.FromResult(token);
}
