package com.foundgine.runtime.configuration;

import com.foundgine.core.semantic.metadata.IntegrationMetadata.ApiDomainMetadata;
import com.foundgine.core.semantic.metadata.IntegrationMetadata.ApiEndpointMetadata;
import com.foundgine.core.semantic.metadata.IntegrationMetadata.AuthenticationMetadata;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Read-only HTTP source for one declared API domain. It resolves the host-owned base URL and credential per call,
 * substitutes path and query templates from caller parameters, never follows redirects (a redirect could carry the
 * credential to another host), and fails closed on any non-2xx status. JSON decoding is supplied by the host so this
 * class carries no serialization dependency. Only GET endpoints are executable here; writes belong to operations.
 */
public final class FoundgineYamlHttpApiSource {
    private static final Pattern TEMPLATE = Pattern.compile("\\{([A-Za-z0-9_]+)}");
    private static final Pattern DURATION = Pattern.compile("(\\d+)(ms|s|m)");
    private static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(30);

    private final ApiDomainMetadata domain;
    private final String baseUrl;
    private final AuthenticationMetadata authentication;
    private final IFoundgineYamlCredentialProvider credentials;
    private final Function<String, Object> jsonDecoder;
    private final HttpClient client;

    public FoundgineYamlHttpApiSource(ApiDomainMetadata domain, Function<String, String> resolveBaseUrl,
            AuthenticationMetadata authentication, IFoundgineYamlCredentialProvider credentials,
            Function<String, Object> jsonDecoder) {
        this.domain = Objects.requireNonNull(domain, "domain");
        Objects.requireNonNull(resolveBaseUrl, "resolveBaseUrl");
        String resolved = resolveBaseUrl.apply(domain.baseUrlRef());
        if (resolved == null || resolved.isBlank())
            throw new IllegalStateException("Base URL reference '" + domain.baseUrlRef() + "' is not configured.");
        this.baseUrl = validateBase(resolved);
        this.authentication = authentication;
        if (authentication != null) Objects.requireNonNull(credentials, "credentials");
        this.credentials = credentials;
        this.jsonDecoder = Objects.requireNonNull(jsonDecoder, "jsonDecoder");
        this.client = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).build();
    }

    /** Executes a GET endpoint; an object response is one row, an array response is many rows. */
    @SuppressWarnings("unchecked")
    public List<Map<String, Object>> read(String endpointId, Map<String, Object> parameters) {
        ApiEndpointMetadata endpoint = domain.endpoints().stream().filter(x -> x.id().equals(endpointId)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Endpoint '" + endpointId + "' is not part of domain '"
                        + domain.id() + "'."));
        if (!"GET".equals(endpoint.method()))
            throw new IllegalStateException("Endpoint '" + endpointId + "' is " + endpoint.method() + "; only GET is readable.");
        Map<String, Object> values = parameters == null ? Map.of() : parameters;

        StringBuilder url = new StringBuilder(baseUrl).append(substitute(endpoint.path(), values, true));
        List<String> query = new ArrayList<>();
        for (Map.Entry<String, String> q : new java.util.TreeMap<>(endpoint.query()).entrySet())
            query.add(encode(q.getKey()) + "=" + substitute(q.getValue(), values, true));
        if (!query.isEmpty()) url.append('?').append(String.join("&", query));

        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url.toString())).GET()
                .timeout(timeout(endpoint.timeout())).header("Accept", "application/json");
        for (Map.Entry<String, String> h : endpoint.headers().entrySet())
            request.header(h.getKey(), substitute(h.getValue(), values, false));
        if (authentication != null) {
            FoundgineYamlResolvedCredential credential = credentials.resolve(authentication);
            if (credential == null)
                throw new IllegalStateException("The host could not resolve credentials for '" + authentication.id() + "'.");
            request.header("Authorization", "Bearer " + credential.secret());
        }

        HttpResponse<String> response;
        try {
            response = client.send(request.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new IllegalStateException("Endpoint '" + endpointId + "' request failed.", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Endpoint '" + endpointId + "' request was interrupted.", e);
        }
        if (response.statusCode() < 200 || response.statusCode() > 299)
            throw new IllegalStateException("Endpoint '" + endpointId + "' returned HTTP " + response.statusCode() + ".");

        Object decoded = jsonDecoder.apply(response.body());
        List<Map<String, Object>> rows = new ArrayList<>();
        if (decoded instanceof Map<?, ?> map) rows.add(new LinkedHashMap<>((Map<String, Object>) map));
        else if (decoded instanceof List<?> list) {
            for (Object item : list) {
                if (!(item instanceof Map<?, ?> m))
                    throw new IllegalStateException("Endpoint '" + endpointId + "' returned a non-object array item.");
                rows.add(new LinkedHashMap<>((Map<String, Object>) m));
            }
        } else throw new IllegalStateException("Endpoint '" + endpointId + "' returned neither an object nor an array.");
        return rows;
    }

    private static String substitute(String template, Map<String, Object> values, boolean encodeValues) {
        Matcher m = TEMPLATE.matcher(template);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            Object value = values.get(m.group(1));
            if (value == null) throw new IllegalStateException("Missing value for template parameter '" + m.group(1) + "'.");
            String text = value.toString();
            m.appendReplacement(out, Matcher.quoteReplacement(encodeValues ? encode(text) : text));
        }
        return m.appendTail(out).toString();
    }

    private static String encode(String value) { return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20"); }

    private static Duration timeout(String declared) {
        if (declared == null) return DEFAULT_TIMEOUT;
        Matcher m = DURATION.matcher(declared.strip());
        if (!m.matches()) throw new IllegalStateException("Unsupported timeout '" + declared + "'.");
        long n = Long.parseLong(m.group(1));
        return switch (m.group(2)) { case "ms" -> Duration.ofMillis(n); case "s" -> Duration.ofSeconds(n); default -> Duration.ofMinutes(n); };
    }

    /** https is required except for loopback hosts, so a credential never travels in clear text off-machine. */
    private static String validateBase(String value) {
        URI uri = URI.create(value);
        String scheme = uri.getScheme();
        boolean loopback = "localhost".equalsIgnoreCase(uri.getHost()) || "127.0.0.1".equals(uri.getHost())
                || "[::1]".equals(uri.getHost());
        if (!("https".equalsIgnoreCase(scheme) || ("http".equalsIgnoreCase(scheme) && loopback)))
            throw new IllegalStateException("Base URL must use https (http is allowed only for loopback).");
        if (uri.getUserInfo() != null) throw new IllegalStateException("Base URL must not embed credentials.");
        return value.endsWith("/") ? value.substring(0, value.length() - 1) : value;
    }
}
