using System.Net.Http.Headers;
using System.Text.Json;

/// <summary>
/// Adds a Keycloak bearer token to every request. The token comes from the password grant of the ONE Keycloak instance that
/// both API arms validate against, is cached, and is refreshed shortly before it expires, so token issuance stays out of the
/// measured request path (the same rule as tools/foundgine-perf/fpbench/auth.py).
/// Enabled only when BENCHMARK_KEYCLOAK_TOKEN_URL is set; otherwise no handler is installed and requests stay anonymous.
/// </summary>
internal sealed class KeycloakTokenHandler : DelegatingHandler
{
    private static readonly TimeSpan RefreshMargin = TimeSpan.FromSeconds(30);

    private readonly string _tokenUrl;
    private readonly string _clientId;
    private readonly string _username;
    private readonly string _password;
    private readonly SemaphoreSlim _gate = new(1, 1);
    private string? _token;
    private DateTimeOffset _expiresAt;

    private KeycloakTokenHandler(string tokenUrl, string clientId, string username, string password)
        : base(new SocketsHttpHandler())
    {
        _tokenUrl = tokenUrl;
        _clientId = clientId;
        _username = username;
        _password = password;
    }

    /// <summary>Returns a handler when the environment configures Keycloak, otherwise null.</summary>
    public static KeycloakTokenHandler? FromEnvironment()
    {
        var tokenUrl = Environment.GetEnvironmentVariable("BENCHMARK_KEYCLOAK_TOKEN_URL");
        if (string.IsNullOrWhiteSpace(tokenUrl)) return null;

        return new KeycloakTokenHandler(
            tokenUrl,
            Environment.GetEnvironmentVariable("BENCHMARK_KEYCLOAK_CLIENT_ID") ?? "coffeebeanery-bench",
            Environment.GetEnvironmentVariable("BENCHMARK_KEYCLOAK_USERNAME") ?? "bench",
            Environment.GetEnvironmentVariable("BENCHMARK_KEYCLOAK_PASSWORD") ?? "dev-password");
    }

    /// <summary>Fetches the first token eagerly, so a wrong URL or password fails the run before any measurement starts.</summary>
    public Task PrefetchAsync(CancellationToken cancellationToken) => GetTokenAsync(cancellationToken);

    protected override async Task<HttpResponseMessage> SendAsync(
        HttpRequestMessage request, CancellationToken cancellationToken)
    {
        request.Headers.Authorization =
            new AuthenticationHeaderValue("Bearer", await GetTokenAsync(cancellationToken));
        return await base.SendAsync(request, cancellationToken);
    }

    private async Task<string> GetTokenAsync(CancellationToken cancellationToken)
    {
        if (_token is not null && DateTimeOffset.UtcNow < _expiresAt - RefreshMargin) return _token;

        await _gate.WaitAsync(cancellationToken);
        try
        {
            if (_token is not null && DateTimeOffset.UtcNow < _expiresAt - RefreshMargin) return _token;

            using var form = new FormUrlEncodedContent(new Dictionary<string, string>
            {
                ["grant_type"] = "password",
                ["client_id"] = _clientId,
                ["username"] = _username,
                ["password"] = _password
            });
            using var tokenRequest = new HttpRequestMessage(HttpMethod.Post, _tokenUrl) { Content = form };
            using var response = await base.SendAsync(tokenRequest, cancellationToken);
            response.EnsureSuccessStatusCode();

            using var document = JsonDocument.Parse(await response.Content.ReadAsStringAsync(cancellationToken));
            _token = document.RootElement.GetProperty("access_token").GetString()
                ?? throw new InvalidOperationException("Keycloak returned no access_token.");
            var lifetime = document.RootElement.TryGetProperty("expires_in", out var expiresIn)
                ? expiresIn.GetInt32()
                : 60;
            _expiresAt = DateTimeOffset.UtcNow.AddSeconds(lifetime);
            return _token;
        }
        finally
        {
            _gate.Release();
        }
    }
}
