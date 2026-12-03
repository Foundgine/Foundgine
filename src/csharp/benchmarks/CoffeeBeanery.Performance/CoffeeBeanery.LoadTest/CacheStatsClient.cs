using System.Text.Json;

record CacheStatsSnapshot(long Requests, long Misses, double HitRate);

/// <summary>
/// Best-effort client for the Foundgine benchmark API's /stats endpoints. Failures return null (and warn) rather
/// than aborting the run, so a target without these endpoints still produces latency/throughput results.
/// </summary>
static class CacheStatsClient
{
    private static Uri StatsUri(string targetUrl, string path) =>
        new(new Uri(targetUrl), path);

    public static async Task ResetAsync(HttpClient client, string targetUrl, bool clearCache)
    {
        try
        {
            using var cts = new CancellationTokenSource(TimeSpan.FromSeconds(5));
            using var response = await client.PostAsync(
                StatsUri(targetUrl, $"/stats/reset?clearCache={(clearCache ? "true" : "false")}"),
                content: null,
                cts.Token);

            if (!response.IsSuccessStatusCode)
                Console.WriteLine($"    WARNING: /stats/reset returned {(int)response.StatusCode}; hit rate may be unreliable.");
        }
        catch (Exception ex)
        {
            Console.WriteLine($"    WARNING: /stats/reset failed ({ex.GetType().Name}); hit rate may be unreliable.");
        }
    }

    public static async Task<CacheStatsSnapshot?> ReadAsync(HttpClient client, string targetUrl)
    {
        try
        {
            using var cts = new CancellationTokenSource(TimeSpan.FromSeconds(5));
            using var response = await client.GetAsync(StatsUri(targetUrl, "/stats"), cts.Token);
            if (!response.IsSuccessStatusCode)
                return null;

            using var doc = JsonDocument.Parse(await response.Content.ReadAsStringAsync(cts.Token));
            var root = doc.RootElement;

            // Result-cache modes (local / shared) report result hits; prefer them whenever any lookup happened,
            // otherwise fall back to the provider-plan cache numbers (cold / warm), as before.
            if (root.TryGetProperty("resultHits", out var resultHits) &&
                root.TryGetProperty("resultMisses", out var resultMisses) &&
                resultHits.GetInt64() + resultMisses.GetInt64() > 0)
            {
                return new CacheStatsSnapshot(
                    resultHits.GetInt64() + resultMisses.GetInt64(),
                    resultMisses.GetInt64(),
                    root.GetProperty("resultHitRate").GetDouble());
            }

            return new CacheStatsSnapshot(
                root.GetProperty("requests").GetInt64(),
                root.GetProperty("misses").GetInt64(),
                root.GetProperty("hitRate").GetDouble());
        }
        catch (Exception ex)
        {
            Console.WriteLine($"    WARNING: /stats read failed ({ex.GetType().Name}); no hit rate reported.");
            return null;
        }
    }
}
