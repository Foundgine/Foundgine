using System;
using System.Collections;
using System.Collections.Generic;
using System.Globalization;
using System.Linq;
using System.Net.Http;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Tasks;
using Foundgine.Core.Semantic.Metadata;

namespace Foundgine.Runtime.Configuration;

/// <summary>
/// Read-only HTTP source for one declared API domain. It resolves the host-owned base URL and credential per call,
/// substitutes path and query templates from caller parameters, never follows redirects (a redirect could carry the
/// credential to another host), and fails closed on any non-2xx status. JSON decoding is supplied by the host so this
/// class carries no serialization dependency. Only GET endpoints are executable here; writes belong to operations.
/// </summary>
public sealed partial class FoundgineYamlHttpApiSource : IDisposable
{
    private static readonly TimeSpan DefaultTimeout = TimeSpan.FromSeconds(30);

    private readonly ApiDomainMetadata _domain;
    private readonly string _baseUrl;
    private readonly IntegrationAuthenticationMetadata? _authentication;
    private readonly IFoundgineYamlCredentialProvider? _credentials;
    private readonly Func<string, object?> _jsonDecoder;
    private readonly HttpClient _client;

    public FoundgineYamlHttpApiSource(ApiDomainMetadata domain, Func<string, string?> resolveBaseUrl,
        IntegrationAuthenticationMetadata? authentication, IFoundgineYamlCredentialProvider? credentials,
        Func<string, object?> jsonDecoder)
    {
        _domain = domain ?? throw new ArgumentNullException(nameof(domain));
        ArgumentNullException.ThrowIfNull(resolveBaseUrl);
        var resolved = resolveBaseUrl(domain.BaseUrlRef);
        if (string.IsNullOrWhiteSpace(resolved))
            throw new InvalidOperationException($"Base URL reference '{domain.BaseUrlRef}' is not configured.");
        _baseUrl = ValidateBase(resolved);
        _authentication = authentication;
        if (authentication is not null) ArgumentNullException.ThrowIfNull(credentials);
        _credentials = credentials;
        _jsonDecoder = jsonDecoder ?? throw new ArgumentNullException(nameof(jsonDecoder));
        _client = new HttpClient(new HttpClientHandler { AllowAutoRedirect = false }) { Timeout = Timeout.InfiniteTimeSpan };
    }

    public void Dispose() => _client.Dispose();

    /// <summary>Executes a GET endpoint; an object response is one row, an array response is many rows.</summary>
    public async Task<IReadOnlyList<IReadOnlyDictionary<string, object?>>> ReadAsync(
        string endpointId, IReadOnlyDictionary<string, object?>? parameters, CancellationToken cancellationToken = default)
    {
        var endpoint = _domain.Endpoints.FirstOrDefault(x => x.Id == endpointId)
            ?? throw new ArgumentException($"Endpoint '{endpointId}' is not part of domain '{_domain.Id}'.");
        if (!string.Equals(endpoint.Method, "GET", StringComparison.Ordinal))
            throw new InvalidOperationException($"Endpoint '{endpointId}' is {endpoint.Method}; only GET is readable.");
        var values = parameters ?? new Dictionary<string, object?>();

        var url = new StringBuilder(_baseUrl).Append(Substitute(endpoint.Path, values, true));
        var query = endpoint.Query.OrderBy(x => x.Key, StringComparer.Ordinal)
            .Select(x => Encode(x.Key) + "=" + Substitute(x.Value, values, true)).ToList();
        if (query.Count > 0) url.Append('?').Append(string.Join('&', query));

        using var request = new HttpRequestMessage(HttpMethod.Get, new Uri(url.ToString(), UriKind.Absolute));
        request.Headers.TryAddWithoutValidation("Accept", "application/json");
        foreach (var header in endpoint.Headers)
            request.Headers.TryAddWithoutValidation(header.Key, Substitute(header.Value, values, false));
        if (_authentication is not null)
        {
            var credential = _credentials!.Resolve(_authentication)
                ?? throw new InvalidOperationException($"The host could not resolve credentials for '{_authentication.Id}'.");
            request.Headers.TryAddWithoutValidation("Authorization", "Bearer " + credential.Secret);
        }

        using var timeout = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
        timeout.CancelAfter(ParseTimeout(endpoint.Timeout));

        string body;
        try
        {
            using var response = await _client.SendAsync(request, HttpCompletionOption.ResponseContentRead, timeout.Token).ConfigureAwait(false);
            var status = (int)response.StatusCode;
            if (status < 200 || status > 299)
                throw new InvalidOperationException($"Endpoint '{endpointId}' returned HTTP {status}.");
            body = await response.Content.ReadAsStringAsync(timeout.Token).ConfigureAwait(false);
        }
        catch (HttpRequestException e)
        {
            throw new InvalidOperationException($"Endpoint '{endpointId}' request failed.", e);
        }
        catch (OperationCanceledException e) when (!cancellationToken.IsCancellationRequested)
        {
            throw new InvalidOperationException($"Endpoint '{endpointId}' request timed out.", e);
        }

        var decoded = _jsonDecoder(body);
        var rows = new List<IReadOnlyDictionary<string, object?>>();
        if (TryCopyObject(decoded, out var single)) rows.Add(single);
        else if (decoded is IEnumerable list && decoded is not string)
        {
            foreach (var item in list)
            {
                if (!TryCopyObject(item, out var row))
                    throw new InvalidOperationException($"Endpoint '{endpointId}' returned a non-object array item.");
                rows.Add(row);
            }
        }
        else throw new InvalidOperationException($"Endpoint '{endpointId}' returned neither an object nor an array.");
        return rows;
    }

    private static bool TryCopyObject(object? value, out IReadOnlyDictionary<string, object?> row)
    {
        switch (value)
        {
            case IReadOnlyDictionary<string, object?> readOnly:
                row = new Dictionary<string, object?>(readOnly, StringComparer.Ordinal);
                return true;
            case IDictionary<string, object?> dictionary:
                row = new Dictionary<string, object?>(dictionary, StringComparer.Ordinal);
                return true;
            default:
                row = null!;
                return false;
        }
    }

    [GeneratedRegex(@"\{([A-Za-z0-9_]+)\}")]
    private static partial Regex Template();

    [GeneratedRegex(@"^(\d+)(ms|s|m)$")]
    private static partial Regex DurationPattern();

    private static string Substitute(string template, IReadOnlyDictionary<string, object?> values, bool encodeValues) =>
        Template().Replace(template, match =>
        {
            var name = match.Groups[1].Value;
            if (!values.TryGetValue(name, out var value) || value is null)
                throw new InvalidOperationException($"Missing value for template parameter '{name}'.");
            // Java's toString() gives "true"/"false"; Convert.ToString would give "True"/"False" and change the URL.
            var text = value is bool flag ? (flag ? "true" : "false")
                : Convert.ToString(value, CultureInfo.InvariantCulture) ?? string.Empty;
            return encodeValues ? Encode(text) : text;
        });

    /// <summary>Percent-encodes everything except RFC 3986 unreserved characters.</summary>
    private static string Encode(string value) => Uri.EscapeDataString(value);

    private static TimeSpan ParseTimeout(string? declared)
    {
        if (declared is null) return DefaultTimeout;
        var match = DurationPattern().Match(declared.Trim());
        if (!match.Success) throw new InvalidOperationException($"Unsupported timeout '{declared}'.");
        var n = long.Parse(match.Groups[1].Value, CultureInfo.InvariantCulture);
        return match.Groups[2].Value switch
        {
            "ms" => TimeSpan.FromMilliseconds(n),
            "s" => TimeSpan.FromSeconds(n),
            _ => TimeSpan.FromMinutes(n),
        };
    }

    /// <summary>https is required except for loopback hosts, so a credential never travels in clear text off-machine.</summary>
    private static string ValidateBase(string value)
    {
        if (!Uri.TryCreate(value, UriKind.Absolute, out var uri))
            throw new InvalidOperationException("Base URL must be an absolute URL.");
        var loopback = string.Equals(uri.Host, "localhost", StringComparison.OrdinalIgnoreCase)
            || uri.Host == "127.0.0.1" || uri.Host == "[::1]";
        var https = string.Equals(uri.Scheme, "https", StringComparison.OrdinalIgnoreCase);
        var http = string.Equals(uri.Scheme, "http", StringComparison.OrdinalIgnoreCase);
        if (!(https || (http && loopback)))
            throw new InvalidOperationException("Base URL must use https (http is allowed only for loopback).");
        if (!string.IsNullOrEmpty(uri.UserInfo)) throw new InvalidOperationException("Base URL must not embed credentials.");
        return value.EndsWith('/') ? value[..^1] : value;
    }
}
