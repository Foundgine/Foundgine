using System.Collections.Concurrent;
using System.Diagnostics;
using System.Globalization;
using System.Text;
using System.Text.Json;

const string query = """
                     query Top50Customers {
                       customer(first: 50) {
                         id
                         customerKey
                         firstName
                         lastName
                         fullName
                         customerBankingRelationship {
                           id
                           customerBankingRelationshipKey
                           contract {
                             id
                             contractKey
                             amount
                             transaction {
                               id
                               transactionKey
                               amount
                               balance
                             }
                           }
                         }
                       }
                     }
                     """;

const string mutation = """
                        mutation UpsertCustomer($input: CustomerInput!) {
                          upsertCustomer(input: $input, onConflict: ["CustomerKey"]) {
                            id
                            customerKey
                            firstName
                            lastName
                            fullName
                          }
                        }
                        """;

var duration = GetInt("BENCHMARK_DURATION_SECONDS", 10);
var warmup = GetInt("BENCHMARK_WARMUP_SECONDS", 3);
var requestTimeoutSeconds = GetInt("BENCHMARK_REQUEST_TIMEOUT_SECONDS", 5);
var readinessTimeoutSeconds = GetInt("BENCHMARK_READINESS_TIMEOUT_SECONDS", 180);
var drainTimeoutSeconds = GetInt("BENCHMARK_RESET_TIMEOUT_SECONDS", 180);
var concurrency = (Environment.GetEnvironmentVariable("BENCHMARK_CONCURRENCY") ?? "1,8,32")
    .Split(',', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries)
    .Select(int.Parse)
    .Where(x => x > 0)
    .Distinct()
    .ToArray();

if (concurrency.Length == 0)
    throw new InvalidOperationException("BENCHMARK_CONCURRENCY must contain at least one positive integer.");

var batchSizes = (Environment.GetEnvironmentVariable("BENCHMARK_BATCH_SIZES") ?? "1,10,50")
    .Split(',', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries)
    .Select(int.Parse)
    .Where(x => x > 0)
    .Distinct()
    .ToArray();

if (batchSizes.Length == 0)
    throw new InvalidOperationException("BENCHMARK_BATCH_SIZES must contain at least one positive integer.");

// Operations to run. Default is unchanged. Add QueryRepeatedPool for the seeded repeated-query cache workload
// (Foundgine cold vs warm only: the Hot Chocolate arm has no 'where' filter, so it cannot serve the pool queries).
var operations = (Environment.GetEnvironmentVariable("BENCHMARK_OPERATIONS") ??
                  "QueryTop50,MutationWholeGraph,MutationThenQuery")
    .Split(',', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries)
    .Select(x => Enum.Parse<BenchmarkOperation>(x, ignoreCase: true))
    .Distinct()
    .ToArray();

if (operations.Length == 0)
    throw new InvalidOperationException("BENCHMARK_OPERATIONS must name at least one operation.");

var poolSize = GetInt("BENCHMARK_POOL_SIZE", 500);
var poolCustomers = GetInt("BENCHMARK_POOL_CUSTOMERS", 1000); // must not exceed COFFEEBEANERY_CUSTOMERS of the fixture
var poolSeed = GetInt("BENCHMARK_POOL_SEED", 20261202);
var poolZipfS = double.TryParse(
    Environment.GetEnvironmentVariable("BENCHMARK_POOL_ZIPF_S"),
    NumberStyles.Float,
    CultureInfo.InvariantCulture,
    out var parsedZipf) && parsedZipf >= 0
    ? parsedZipf
    : 1.0;

// Which customers the mutation workloads upsert.
//   spread (default): every request takes the next window of customers (per worker, wrapping over the first
//                     BENCHMARK_MUTATION_CUSTOMERS rows), so concurrent requests rarely touch the same rows.
//   fixed:            legacy behaviour, every request upserts customers 1..batch. All workers then fight over the
//                     same rows, which measures row-lock contention rather than the API.
var mutationKeySpread = !string.Equals(
    Environment.GetEnvironmentVariable("BENCHMARK_MUTATION_KEYS"), "fixed", StringComparison.OrdinalIgnoreCase);
var mutationKeySpan = mutationKeySpread ? Math.Max(1, GetInt("BENCHMARK_MUTATION_CUSTOMERS", poolCustomers)) : 0;

// Report result-cache / plan-cache statistics from the target's /stats endpoint for every operation (not only the
// repeated-query pool). Needed for the scale-out experiment; harmless (warns once) for targets without /stats.
var collectCacheStats = string.Equals(
    Environment.GetEnvironmentVariable("BENCHMARK_CACHE_STATS"), "true", StringComparison.OrdinalIgnoreCase);

QueryPool? queryPool = operations.Contains(BenchmarkOperation.QueryRepeatedPool)
    ? new QueryPool(poolSize, poolZipfS, poolSeed, poolCustomers,
        i => $"Customer{i}") // fixture FirstName; unique per customer
    { BatchDocuments = GetInt("BENCHMARK_POOL_BATCH_DOCUMENTS", 50) }
    : null;

// The repeated-query pool honours BENCHMARK_BATCH_SIZES too, but only when it is set explicitly: unset, it stays at
// batch 1 (the mutation workloads keep their 1,10,50 default).
var poolBatchSizes = string.IsNullOrWhiteSpace(Environment.GetEnvironmentVariable("BENCHMARK_BATCH_SIZES"))
    ? new[] { 1 }
    : batchSizes;

var dockerMetricsContainer = Environment.GetEnvironmentVariable("BENCHMARK_DOCKER_CONTAINER");
var failOnErrors = string.Equals(
    Environment.GetEnvironmentVariable("BENCHMARK_FAIL_ON_ERRORS"),
    "true",
    StringComparison.OrdinalIgnoreCase);

var reportDirectory =
    Environment.GetEnvironmentVariable("BENCHMARK_REPORT_DIRECTORY") ?? "/reports";

Directory.CreateDirectory(reportDirectory);

var targetName = GetRequiredEnvironmentVariable("BENCHMARK_TARGET_NAME");
var targetUrl = GetRequiredEnvironmentVariable("BENCHMARK_TARGET_URL");

var targets = new[]
{
    new Target(targetName, targetUrl)
};

// When BENCHMARK_KEYCLOAK_TOKEN_URL is set, every request carries a bearer token from the Keycloak instance that BOTH API arms
// validate against (see KeycloakTokenHandler). Otherwise the client is anonymous, as before.
var tokenHandler = KeycloakTokenHandler.FromEnvironment();
if (tokenHandler is not null) await tokenHandler.PrefetchAsync(CancellationToken.None);

using var client = tokenHandler is null
    ? new HttpClient { Timeout = Timeout.InfiniteTimeSpan }   // request cancellation is controlled explicitly below
    : new HttpClient(tokenHandler) { Timeout = Timeout.InfiniteTimeSpan };

client.DefaultRequestHeaders.UserAgent.ParseAdd(
    "Foundgine-CoffeeBeanery-Benchmark/3.0");

Console.WriteLine("==============================================");
Console.WriteLine(" CoffeeBeanery / Single API Benchmark");
Console.WriteLine("==============================================");
Console.WriteLine($"Warm-up:              {warmup}s");
Console.WriteLine($"Measurement:          {duration}s");
Console.WriteLine($"Request timeout:      {requestTimeoutSeconds}s");
Console.WriteLine($"Readiness timeout:    {readinessTimeoutSeconds}s");
Console.WriteLine($"Drain timeout:        {drainTimeoutSeconds}s");
Console.WriteLine($"Concurrency:          {string.Join(", ", concurrency)}");
Console.WriteLine($"Batch sizes:           {string.Join(", ", batchSizes)}");
Console.WriteLine($"Docker metrics:        {dockerMetricsContainer ?? "disabled"}");
Console.WriteLine($"Operations:           {string.Join(", ", operations)}");
if (queryPool is not null)
    Console.WriteLine($"Query pool:           {queryPool.Describe()}");
Console.WriteLine(mutationKeySpread
    ? $"Mutation keys:        spread over customers 1..{mutationKeySpan}"
    : "Mutation keys:        fixed (customers 1..batch, legacy)");
Console.WriteLine($"Cache stats:          {(collectCacheStats ? "all operations" : "repeated-query pool only")}");
Console.WriteLine();

await WaitForTargetsAsync(targets, client, readinessTimeoutSeconds);

// One-shot correctness probe for every batch size, before any load. It prints the server's actual error text, so a
// batch size that does not work is diagnosed in the first seconds of the run instead of surfacing as a column of
// errors in the report.
if (operations.Any(o => o is BenchmarkOperation.MutationWholeGraph or BenchmarkOperation.MutationThenQuery))
{
    Console.WriteLine("== Batch probe ==");
    foreach (var target in targets)
        foreach (var probeBatch in batchSizes)
            await ProbeBatchAsync(client, target, probeBatch, requestTimeoutSeconds);
    Console.WriteLine();
}

if (queryPool is not null)
{
    Console.WriteLine("== Query batch probe ==");
    foreach (var target in targets)
        foreach (var probeBatch in poolBatchSizes)
            await ProbeQueryBatchAsync(client, target, queryPool, probeBatch, requestTimeoutSeconds);
    Console.WriteLine();
}

var results = new List<BenchmarkResult>();

foreach (var operation in operations)
{
    Console.WriteLine($"== {BenchmarkOperationExtensions.DisplayName(operation)} ==");

    foreach (var target in targets)
    {
        var operationBatchSizes =
            operation is BenchmarkOperation.MutationWholeGraph or BenchmarkOperation.MutationThenQuery
                ? batchSizes
                : operation == BenchmarkOperation.QueryRepeatedPool ? poolBatchSizes : new[] { 1 };

        foreach (var batchSize in operationBatchSizes)
        {
            if (operation is not BenchmarkOperation.QueryTop50)
                Console.WriteLine($"  Batch size={batchSize}");

            foreach (var c in concurrency)
            {
                Console.WriteLine(
                    $"  {target.Name} C={c} batch={batchSize}: warm-up...");

                // Pool workload: every concurrency level starts from an EMPTY warm cache (the API swaps in a fresh
                // one) so levels are independent and the warm-up fills it exactly like a real ramp-up.
                var isPool = operation == BenchmarkOperation.QueryRepeatedPool || collectCacheStats;
                if (isPool)
                {
                    await CacheStatsClient.ResetAsync(client, target.Url, clearCache: true);
                    // Replicas notice a cache clear through Redis within ~200 ms; wait so the warm-up starts empty.
                    await Task.Delay(600);
                }

                InstanceTracker.Reset();

                var warmupResult =
                    await Run(
                        target,
                        operation,
                        c,
                        batchSize,
                        warmup,
                        requestTimeoutSeconds,
                        drainTimeoutSeconds,
                        client,
                        dockerMetricsContainer,
                        queryPool,
                        phase: 0,
                        mutationKeySpan: mutationKeySpan);

                Console.WriteLine(
                    $"    warm-up completed={warmupResult.Requests}, " +
                    $"errors={warmupResult.Errors}, " +
                    $"timeouts={warmupResult.Timeouts}, " +
                    $"cancelled={warmupResult.Cancelled}");

                // Warm-up is diagnostic. A slow/erroring warm-up request must
                // not prevent the actual measurement from running as long as
                // at least one request completed successfully.
                if (warmupResult.Errors != 0 || warmupResult.Timeouts != 0)
                {
                    Console.WriteLine(
                        $"    PREFLIGHT WARNING: {DescribeFirstError(warmupResult)}");
                }

                if (warmupResult.Requests == 0)
                {
                    Console.WriteLine(
                        "    PREFLIGHT FAILED: zero completed requests.");

                    results.Add(BenchmarkResult.Failed(operation, target, c, batchSize, 1));
                    continue;
                }

                Console.WriteLine(
                    $"  {target.Name} C={c} batch={batchSize}: measuring...");

                // Counters only (cache keeps what warm-up put in it): the reported hit rate covers the
                // measurement phase alone, with the cache in steady state.
                if (isPool)
                    await CacheStatsClient.ResetAsync(client, target.Url, clearCache: false);

                InstanceTracker.Reset();

                var result =
                    await Run(
                        target,
                        operation,
                        c,
                        batchSize,
                        duration,
                        requestTimeoutSeconds,
                        drainTimeoutSeconds,
                        client,
                        dockerMetricsContainer,
                        queryPool,
                        phase: 1,
                        mutationKeySpan: mutationKeySpan);

                var cacheStats = isPool
                    ? await CacheStatsClient.ReadAsync(client, target.Url)
                    : null;

                var benchmark = new BenchmarkResult(
                    operation,
                    target.Name,
                    c,
                    batchSize,
                    result.RequestsPerSecond,
                    result.RequestsPerSecond * batchSize,
                    Percentile(result.Latencies, .50),
                    Percentile(result.Latencies, .95),
                    Percentile(result.Latencies, .99),
                    result.Errors + result.Timeouts,
                    result.CpuAveragePercent,
                    result.CpuMaxPercent,
                    result.MemoryAverageMb,
                    result.MemoryMaxMb,
                    result.MemoryEndMb,
                    result.Requests > 0 && result.Errors == 0 && result.Timeouts == 0,
                    cacheStats?.HitRate,
                    cacheStats?.Requests ?? 0);

                results.Add(benchmark);

                Console.WriteLine(
                    $"    RPS={benchmark.RequestsPerSecond:F2} " +
                    $"logical/s={benchmark.LogicalRequestsPerSecond:F2} " +
                    $"p50={benchmark.P50Ms:F1}ms " +
                    $"p95={benchmark.P95Ms:F1}ms " +
                    $"p99={benchmark.P99Ms:F1}ms " +
                    $"CPU avg/max={benchmark.CpuAveragePercent:F1}%/{benchmark.CpuMaxPercent:F1}% " +
                    $"MEM avg/max/end={benchmark.MemoryAverageMb:F1}/{benchmark.MemoryMaxMb:F1}/{benchmark.MemoryEndMb:F1}MB " +
                    $"completed={result.Requests} errors={result.Errors} timeouts={result.Timeouts}" +
                    (benchmark.CacheHitRate is { } hitRate
                        ? $" cacheHitRate={hitRate:P1} (server requests={benchmark.CacheRequests})"
                        : string.Empty));

                Console.WriteLine($"    Replicas that answered: {InstanceTracker.Describe()}");

                if (result.Errors != 0 || result.Timeouts != 0)
                    Console.WriteLine($"    First error: {DescribeFirstError(result)}");
            }

            Console.WriteLine();
        }
    }
}

var timestamp =
    DateTimeOffset.UtcNow.ToString(
        "yyyyMMdd-HHmmss",
        CultureInfo.InvariantCulture);

var report = new BenchmarkReport(
    DateTimeOffset.UtcNow,
    warmup,
    duration,
    requestTimeoutSeconds,
    readinessTimeoutSeconds,
    drainTimeoutSeconds,
    concurrency,
    results);

var safeTargetName = string.Concat(
    targetName.Select(c => char.IsLetterOrDigit(c) ? c : '-'));

var jsonPath =
    Path.Combine(
        reportDirectory,
        $"benchmark-{safeTargetName}-{timestamp}.json");

var csvPath =
    Path.Combine(
        reportDirectory,
        $"benchmark-{safeTargetName}-{timestamp}.csv");

var mdPath =
    Path.Combine(
        reportDirectory,
        $"benchmark-{safeTargetName}-{timestamp}.md");

await File.WriteAllTextAsync(
    jsonPath,
    JsonSerializer.Serialize(
        report,
        new JsonSerializerOptions
        {
            WriteIndented = true
        }));

var csv = new StringBuilder();

csv.AppendLine(
    "operation,target,concurrency,batch_size,requests_per_second,logical_requests_per_second," +
    "p50_ms,p95_ms,p99_ms,cpu_avg_percent,cpu_max_percent,memory_avg_mb,memory_max_mb,memory_end_mb,errors,successful,cache_hit_rate");

foreach (var r in results)
{
    csv.AppendLine(
        string.Join(',',
            Csv(BenchmarkOperationExtensions.DisplayName(r.Operation)),
            Csv(r.Target),
            r.Concurrency,
            r.BatchSize,
            Number(r.RequestsPerSecond),
            Number(r.LogicalRequestsPerSecond),
            Number(r.P50Ms),
            Number(r.P95Ms),
            Number(r.P99Ms),
            Number(r.CpuAveragePercent),
            Number(r.CpuMaxPercent),
            Number(r.MemoryAverageMb),
            Number(r.MemoryMaxMb),
            Number(r.MemoryEndMb),
            r.Errors,
            r.Successful,
            r.CacheHitRate is { } hr ? Number(hr * 100) : ""));
}

await File.WriteAllTextAsync(csvPath, csv.ToString());
await File.WriteAllTextAsync(mdPath, BuildMarkdownReport(report));

Console.WriteLine("==============================================");
Console.WriteLine(" Benchmark completed");
Console.WriteLine("==============================================");
Console.WriteLine($"JSON report: {jsonPath}");
Console.WriteLine($"CSV report:  {csvPath}");
Console.WriteLine($"Markdown:    {mdPath}");

if (failOnErrors)
{
    var failedResults = results.Count(r => !r.Successful);

    if (failedResults > 0)
    {
        Console.Error.WriteLine(
            $"BENCHMARK FAILED: {failedResults} measurement(s) reported errors or timeouts.");
        Environment.ExitCode = 1;
    }
}

static async Task WaitForTargetsAsync(
    IReadOnlyList<Target> targets,
    HttpClient client,
    int readinessTimeoutSeconds)
{
    foreach (var target in targets)
    {
        var health = ToHealthUrl(target.Url);
        var deadline = Stopwatch.StartNew();
        var ready = false;

        while (deadline.Elapsed < TimeSpan.FromSeconds(readinessTimeoutSeconds))
        {
            try
            {
                using var timeoutCts = new CancellationTokenSource(TimeSpan.FromSeconds(2));
                using var response = await client.GetAsync(health, timeoutCts.Token);

                if (response.IsSuccessStatusCode)
                {
                    Console.WriteLine($"Ready: {target.Name}");
                    ready = true;
                    break;
                }
            }
            catch
            {
                // Target is still starting.
            }

            await Task.Delay(1000);
        }

        if (!ready)
        {
            throw new InvalidOperationException(
                $"Target did not become ready within {readinessTimeoutSeconds}s: " +
                $"{target.Name} ({health})");
        }
    }

    Console.WriteLine();
}

static async Task<RunResult> Run(
    Target target,
    BenchmarkOperation operation,
    int concurrency,
    int batchSize,
    int seconds,
    int requestTimeoutSeconds,
    int drainTimeoutSeconds,
    HttpClient client,
    string? dockerContainer,
    QueryPool? pool = null,
    int phase = 0,
    int mutationKeySpan = 0)
{
    var latencies = new ConcurrentBag<double>();
    var errors = 0;
    var timeouts = 0;
    var requests = 0L;
    string? firstError = null;

    // IMPORTANT:
    // Do not cancel worker tasks at the phase boundary.
    // The old implementation used a CancellationToken to stop the phase,
    // which created a race where workers could observe cancellation before
    // starting their first request. That produced:
    //
    //   completed=0, errors=0, timeouts=0, cancelled=N
    //
    // The benchmark phase is now controlled only by a deadline. Workers stop
    // STARTING new requests after the deadline, while any request already in
    // flight is allowed to finish (or hit its request timeout).
    var deadline = Stopwatch.StartNew();
    using var metricsCts = new CancellationTokenSource();
    var metricsTask = dockerContainer is null
        ? Task.FromResult(new DockerMetrics())
        : SampleDockerMetricsAsync(dockerContainer, metricsCts.Token, deadline, TimeSpan.FromSeconds(seconds));

    var workers = Enumerable.Range(0, concurrency)
        .Select(workerId => WorkerAsync(workerId))
        .ToArray();

    // Wait until every worker has stopped naturally.
    // There is deliberately no phase cancellation here.
    var allWorkers = Task.WhenAll(workers);

    var completed = await Task.WhenAny(
        allWorkers,
        Task.Delay(TimeSpan.FromSeconds(
            Math.Max(
                seconds + requestTimeoutSeconds + 5,
                drainTimeoutSeconds))));

    if (completed != allWorkers)
    {
        // This should only happen if the entire worker group has exceeded the
        // configured safety drain period. Do not cancel HTTP requests here:
        // cancellation would corrupt the benchmark accounting.
        Console.WriteLine(
            $"    WARNING: {target.Name} C={concurrency} " +
            $"did not drain within {drainTimeoutSeconds}s.");
    }

    try
    {
        await allWorkers;
    }
    catch
    {
        // WorkerAsync captures request-level failures.
    }

    metricsCts.Cancel();
    var metrics = await metricsTask;

    return new RunResult(
        requests,
        errors,
        timeouts,
        0,
        latencies.ToArray(),
        seconds,
        firstError,
        0,
        metrics.CpuAveragePercent,
        metrics.CpuMaxPercent,
        metrics.MemoryAverageMb,
        metrics.MemoryMaxMb,
        metrics.MemoryEndMb);

    async Task WorkerAsync(int workerId)
    {
        // Seeded per (pool seed, phase, worker): the same worker index draws the same query sequence in the cold
        // and warm runs. Warm-up and measurement use different streams so measurement is not a replay of warm-up.
        var rng = pool is null
            ? null
            : new Random(unchecked(pool.Seed * 1000003 + phase * 7919 + workerId));

        // First customer index of this worker's next mutation window. Worker w, request n starts at
        // (w + n * concurrency) * batchSize, wrapping over the key span, so concurrent requests use disjoint windows
        // until the span is exhausted. mutationKeySpan == 0 keeps the legacy "always customers 1..batch".
        var sequence = 0L;
        int NextKeyStart()
        {
            if (mutationKeySpan <= 0) return 0;
            var window = workerId + sequence++ * concurrency;
            return (int)(window * batchSize % Math.Max(mutationKeySpan, batchSize));
        }

        while (deadline.Elapsed < TimeSpan.FromSeconds(seconds))
        {
            if (operation == BenchmarkOperation.MutationThenQuery)
            {
                await RunMutationThenQueryAsync();
                continue;
            }

            var body = operation switch
            {
                BenchmarkOperation.QueryTop50 => JsonSerializer.Serialize(new { query }),
                BenchmarkOperation.QueryRepeatedPool => pool!.PickBody(rng!, batchSize),
                _ => JsonSerializer.Serialize(BuildMutationBatch(batchSize, NextKeyStart(), mutationKeySpan))
            };

            using var content = new StringContent(
                body,
                Encoding.UTF8,
                "application/json");

            using var requestCts = new CancellationTokenSource(
                TimeSpan.FromSeconds(requestTimeoutSeconds));

            var stopwatch = Stopwatch.StartNew();

            try
            {
                using var response = await client.PostAsync(
                    target.Url,
                    content,
                    requestCts.Token);

                var responseBody =
                    await response.Content.ReadAsStringAsync();

                stopwatch.Stop();
                InstanceTracker.Observe(response);

                Interlocked.Increment(ref requests);
                latencies.Add(stopwatch.Elapsed.TotalMilliseconds);

                if (!response.IsSuccessStatusCode ||
                    responseBody.Contains(
                        "\"errors\"",
                        StringComparison.OrdinalIgnoreCase))
                {
                    Interlocked.Increment(ref errors);

                    Interlocked.CompareExchange(
                        ref firstError,
                        responseBody,
                        null);
                }
            }
            catch (OperationCanceledException)
                when (requestCts.IsCancellationRequested)
            {
                stopwatch.Stop();

                Interlocked.Increment(ref timeouts);

                Interlocked.CompareExchange(
                    ref firstError,
                    $"request timeout after {requestTimeoutSeconds}s",
                    null);
            }
            catch (Exception ex)
            {
                stopwatch.Stop();

                Interlocked.Increment(ref errors);

                Interlocked.CompareExchange(
                    ref firstError,
                    ex.ToString(),
                    null);
            }

            // The deadline is checked again at the top of the loop.
            // Therefore an in-flight request that finishes after the phase
            // boundary is counted, but no new request is started.
        }

        // Upsert-then-select as ONE measured logical unit: upsert existing deterministic
        // Customer rows, then immediately execute the exact same QueryTop50 graph
        // used by the standalone query benchmark. One stopwatch spans both calls
        // so p50/p95/p99 represent the complete write-then-refetch client path.
        async Task RunMutationThenQueryAsync()
        {
            var stopwatch = Stopwatch.StartNew();
            string? errorBody = null;
            var timedOut = false;

            async Task<bool> PostAsync(string requestBody)
            {
                using var content = new StringContent(requestBody, Encoding.UTF8, "application/json");
                using var requestCts = new CancellationTokenSource(TimeSpan.FromSeconds(requestTimeoutSeconds));

                try
                {
                    using var response = await client.PostAsync(target.Url, content, requestCts.Token);
                    var responseBody = await response.Content.ReadAsStringAsync();
                    InstanceTracker.Observe(response);

                    if (!response.IsSuccessStatusCode ||
                        responseBody.Contains("\"errors\"", StringComparison.OrdinalIgnoreCase))
                    {
                        errorBody ??= responseBody;
                        return false;
                    }

                    return true;
                }
                catch (OperationCanceledException) when (requestCts.IsCancellationRequested)
                {
                    timedOut = true;
                    errorBody ??= $"request timeout after {requestTimeoutSeconds}s";
                    return false;
                }
                catch (Exception ex)
                {
                    errorBody ??= ex.ToString();
                    return false;
                }
            }

            var mutationOk = await PostAsync(
                JsonSerializer.Serialize(BuildMutationBatch(batchSize, NextKeyStart(), mutationKeySpan)));

            // Only refetch if the write succeeded - charging read latency against
            // a failed write would misrepresent both halves of the measurement.
            var queryOk = mutationOk && await PostAsync(JsonSerializer.Serialize(new { query }));

            stopwatch.Stop();
            Interlocked.Increment(ref requests);
            latencies.Add(stopwatch.Elapsed.TotalMilliseconds);

            if (!mutationOk || !queryOk)
            {
                if (timedOut)
                    Interlocked.Increment(ref timeouts);
                else
                    Interlocked.Increment(ref errors);

                Interlocked.CompareExchange(ref firstError, errorBody, null);
            }
        }
    }
}

// One HTTP request carrying `batchSize` independent upserts.
//   batch 1:  the original single-mutation request (operation UpsertCustomer, one $input variable).
//   batch >1: ONE document with `batchSize` aliased root fields m1..mN. Every field takes its own variable
//             ($i1..$iN, type CustomerInput!), exactly like the batch-1 request does, so the server's variable
//             coercion path is the same for every batch size and no values are pasted into the query text.
// Customers are startIndex+1 .. startIndex+batchSize, wrapping at `span` (span <= 0: no wrapping).
static object BuildMutationBatch(int batchSize, int startIndex = 0, int span = 0)
{
    int CustomerAt(int offset)
    {
        var index = startIndex + offset;
        return span > 0 ? index % span + 1 : index + 1;
    }

    if (batchSize == 1)
    {
        return new
        {
            query = mutation,
            operationName = "UpsertCustomer",
            variables = new
            {
                input = CreateUpsertInput(CustomerAt(0))
            }
        };
    }

    var sb = new StringBuilder();
    var variables = new Dictionary<string, object>(batchSize);

    sb.Append("mutation BenchmarkUpsertBatch(");
    for (var i = 1; i <= batchSize; i++)
    {
        if (i > 1) sb.Append(", ");
        sb.Append("$i").Append(i).Append(": CustomerInput!");
    }

    sb.AppendLine(") {");
    for (var i = 1; i <= batchSize; i++)
    {
        sb.Append("  m").Append(i)
            .Append(": upsertCustomer(input: $i").Append(i)
            .AppendLine(", onConflict: [\"CustomerKey\"]) { id customerKey firstName lastName fullName }");
        variables["i" + i] = CreateUpsertInput(CustomerAt(i - 1));
    }

    sb.AppendLine("}");
    return new { query = sb.ToString(), operationName = "BenchmarkUpsertBatch", variables };
}

static async Task ProbeBatchAsync(HttpClient client, Target target, int batchSize, int timeoutSeconds)
{
    var payload = JsonSerializer.Serialize(BuildMutationBatch(batchSize));
    using var content = new StringContent(payload, Encoding.UTF8, "application/json");
    using var cts = new CancellationTokenSource(TimeSpan.FromSeconds(Math.Max(timeoutSeconds, 15)));

    try
    {
        using var response = await client.PostAsync(target.Url, content, cts.Token);
        var body = await response.Content.ReadAsStringAsync(cts.Token);

        if (!response.IsSuccessStatusCode || body.Contains("\"errors\"", StringComparison.OrdinalIgnoreCase))
        {
            Console.WriteLine($"  batch={batchSize}: FAILED (HTTP {(int)response.StatusCode}) {Truncate(body, 1500)}");
            return;
        }

        using var doc = JsonDocument.Parse(body);
        var returned = doc.RootElement.TryGetProperty("data", out var data) && data.ValueKind == JsonValueKind.Object
            ? data.EnumerateObject().Count(p => p.Value.ValueKind == JsonValueKind.Object)
            : 0;

        // A single unaliased mutation returns one object under its field name; a batch returns one per alias.
        Console.WriteLine(returned == batchSize
            ? $"  batch={batchSize}: OK ({returned} results)"
            : $"  batch={batchSize}: WRONG RESULT COUNT, expected {batchSize}, got {returned}: {Truncate(body, 600)}");
    }
    catch (Exception ex)
    {
        Console.WriteLine($"  batch={batchSize}: FAILED ({ex.GetType().Name}) {ex.Message}");
    }
}

// One request of each batch size before any load: every aliased root field must come back with rows.
static async Task ProbeQueryBatchAsync(HttpClient client, Target target, QueryPool pool, int batchSize, int timeoutSeconds)
{
    using var content = new StringContent(pool.PickBody(new Random(1), batchSize), Encoding.UTF8, "application/json");
    using var cts = new CancellationTokenSource(TimeSpan.FromSeconds(Math.Max(timeoutSeconds, 60)));

    try
    {
        using var response = await client.PostAsync(target.Url, content, cts.Token);
        var body = await response.Content.ReadAsStringAsync(cts.Token);

        if (!response.IsSuccessStatusCode || body.Contains("\"errors\"", StringComparison.OrdinalIgnoreCase))
        {
            Console.WriteLine($"  batch={batchSize}: FAILED (HTTP {(int)response.StatusCode}) {Truncate(body, 1500)}");
            return;
        }

        using var doc = JsonDocument.Parse(body);
        var returned = doc.RootElement.TryGetProperty("data", out var data) && data.ValueKind == JsonValueKind.Object
            ? data.EnumerateObject().Count(p => p.Value.ValueKind == JsonValueKind.Array && p.Value.GetArrayLength() > 0)
            : 0;
        Console.WriteLine(returned == batchSize
            ? $"  batch={batchSize}: OK ({returned} results, {body.Length:N0} characters)"
            : $"  batch={batchSize}: WRONG RESULT COUNT, expected {batchSize} non-empty, got {returned}: {Truncate(body, 600)}");
    }
    catch (Exception ex)
    {
        Console.WriteLine($"  batch={batchSize}: FAILED ({ex.GetType().Name}) {ex.Message}");
    }
}

static string Truncate(string value, int max) =>
    value.Length <= max ? value : value[..max] + "...";

static object CreateUpsertInput(int customerId)
{
    return new
    {
        customerKey = DeterministicGuid("customer", customerId),
        firstName = "Benchmark",
        lastName = "Customer",
        fullName = $"Benchmark Customer {customerId}"
    };
}

static Guid DeterministicGuid(string prefix, int value) =>
    GuidUtility.Create(
        GuidUtility.UrlNamespace,
        $"coffee-beanery/{prefix}/{value}");


static async Task<DockerMetrics> SampleDockerMetricsAsync(string container, CancellationToken cancellationToken,
    Stopwatch phase, TimeSpan duration)
{
    var cpu = new List<double>();
    var mem = new List<double>();
    string? firstError = null;
    var failures = 0;
    while (!cancellationToken.IsCancellationRequested && phase.Elapsed < duration + TimeSpan.FromSeconds(2))
    {
        var (sample, error) = await ReadDockerStatsAsync(container);
        if (sample is not null)
        {
            cpu.Add(sample.Value.CpuPercent);
            mem.Add(sample.Value.MemoryMb);
        }
        else
        {
            failures++;
            firstError ??= error;
        }

        try
        {
            await Task.Delay(500, cancellationToken);
        }
        catch (OperationCanceledException)
        {
            break;
        }
    }

    // Never report a failed collector as a measured zero: say so, loudly, once per phase.
    if (cpu.Count == 0)
    {
        Console.WriteLine(
            $"    WARNING: docker metrics for '{container}' produced 0 samples ({failures} failures). " +
            $"CPU/memory columns for this row are NOT measured. First error: {firstError ?? "none"}");
    }
    else if (failures > 0)
    {
        Console.WriteLine(
            $"    WARNING: docker metrics for '{container}': {cpu.Count} samples, {failures} failures. First error: {firstError}");
    }

    return new DockerMetrics(
        cpu.Count == 0 ? 0 : cpu.Average(),
        cpu.Count == 0 ? 0 : cpu.Max(),
        mem.Count == 0 ? 0 : mem.Average(),
        mem.Count == 0 ? 0 : mem.Max(),
        mem.Count == 0 ? 0 : mem[^1],
        cpu.Count,
        firstError);
}

// NOTE: the Go template below is deliberately NOT an interpolated string. In `$"..."` the C# compiler collapses
// `{{` to `{`, which turned the template into the invalid `{.CPUPerc}` and made every sample fail silently (all-zero
// CPU/memory in the published reports). Arguments are passed as a list, so no shell quoting is involved either.
static string DockerStatsFormat() => "{{.CPUPerc}};{{.MemUsage}}";

static async Task<((double CpuPercent, double MemoryMb)? Sample, string? Error)> ReadDockerStatsAsync(string container)
{
    var psi = new ProcessStartInfo("docker")
        { UseShellExecute = false, RedirectStandardOutput = true, RedirectStandardError = true, CreateNoWindow = true };
    psi.ArgumentList.Add("stats");
    psi.ArgumentList.Add("--no-stream");
    psi.ArgumentList.Add("--format");
    psi.ArgumentList.Add(DockerStatsFormat());
    psi.ArgumentList.Add(container);

    try
    {
        using var process = Process.Start(psi);
        if (process is null) return (null, "could not start the docker CLI");
        var stdoutTask = process.StandardOutput.ReadToEndAsync();
        var stderrTask = process.StandardError.ReadToEndAsync();
        await process.WaitForExitAsync();
        var output = (await stdoutTask).Trim();
        var stderr = (await stderrTask).Trim();
        if (process.ExitCode != 0)
            return (null, $"docker stats exited {process.ExitCode}: {stderr}");
        if (string.IsNullOrWhiteSpace(output))
            return (null, $"docker stats returned no output. {stderr}".Trim());

        var parts = output.Split(';', 2);
        if (parts.Length != 2 ||
            !double.TryParse(parts[0].Trim().TrimEnd('%'), NumberStyles.Float, CultureInfo.InvariantCulture, out var cpu))
            return (null, $"unparseable docker stats row: '{output}'");

        var usage = parts[1].Split('/', 2)[0].Trim();
        var mem = ParseDockerSizeToMb(usage);
        return mem is null ? (null, $"unparseable docker memory value: '{usage}'") : ((cpu, mem.Value), null);
    }
    catch (Exception ex)
    {
        // Typically "docker: not found" when the loader runs inside a container without the CLI/socket.
        return (null, $"{ex.GetType().Name}: {ex.Message}");
    }
}

// docker prints decimal (kB, MB, GB) and binary (KiB, MiB, GiB) units; the report column is MiB.
static double? ParseDockerSizeToMb(string text)
{
    var m = System.Text.RegularExpressions.Regex.Match(text, @"^\s*([0-9]*\.?[0-9]+)\s*([A-Za-z]+)\s*$");
    if (!m.Success ||
        !double.TryParse(m.Groups[1].Value, NumberStyles.Float, CultureInfo.InvariantCulture, out var value))
        return null;
    double bytes = m.Groups[2].Value.ToLowerInvariant() switch
    {
        "b" => value,
        "kb" => value * 1e3,
        "mb" => value * 1e6,
        "gb" => value * 1e9,
        "kib" => value * 1024,
        "mib" => value * 1024 * 1024,
        "gib" => value * 1024 * 1024 * 1024,
        _ => double.NaN
    };
    return double.IsNaN(bytes) ? null : bytes / (1024.0 * 1024.0);
}

static string ToHealthUrl(string url)
{
    // The Foundgine benchmark API serves /graphql/{cold|warm|local|shared}; all of them live next to /health.
    if (url.EndsWith("/graphql/cold", StringComparison.OrdinalIgnoreCase) ||
        url.EndsWith("/graphql/warm", StringComparison.OrdinalIgnoreCase) ||
        url.EndsWith("/graphql/local", StringComparison.OrdinalIgnoreCase) ||
        url.EndsWith("/graphql/shared", StringComparison.OrdinalIgnoreCase))
    {
        return url[..url.LastIndexOf("/graphql", StringComparison.OrdinalIgnoreCase)] + "/health";
    }

    if (url.EndsWith("/graphql", StringComparison.OrdinalIgnoreCase))
        return url[..^"/graphql".Length] + "/health";

    return url.TrimEnd('/') + "/health";
}

static string GetRequiredEnvironmentVariable(string name) =>
    Environment.GetEnvironmentVariable(name) is { Length: > 0 } value
        ? value
        : throw new InvalidOperationException(
            $"Required environment variable '{name}' is not set.");

static double Percentile(
    double[] values,
    double percentile)
{
    if (values.Length == 0)
        return 0;

    Array.Sort(values);

    var index =
        (int)Math.Ceiling(
            percentile * values.Length) - 1;

    return values[
        Math.Clamp(
            index,
            0,
            values.Length - 1)];
}

static int GetInt(
    string name,
    int fallback) =>
    int.TryParse(
        Environment.GetEnvironmentVariable(name),
        out var value) &&
    value > 0
        ? value
        : fallback;

static string Csv(string value) =>
    $"\"{value.Replace("\"", "\"\"", StringComparison.Ordinal)}\"";

static string Number(double value) =>
    double.IsNaN(value) ||
    double.IsInfinity(value)
        ? ""
        : value.ToString(
            "F2",
            CultureInfo.InvariantCulture);

static string DescribeFirstError(RunResult result) =>
    result.FirstError ??
    (result.Timeouts > 0
        ? "request timeout"
        : result.Errors > 0
            ? "request returned an error"
            : "no error");

static string BuildMarkdownReport(
    BenchmarkReport report)
{
    var sb = new StringBuilder();

    sb.AppendLine("# CoffeeBeanery / Three API Performance Benchmark");
    sb.AppendLine();
    sb.AppendLine($"- Generated: `{report.GeneratedAt:O}`");
    sb.AppendLine($"- Warm-up: `{report.WarmupSeconds}s`");
    sb.AppendLine($"- Measurement: `{report.DurationSeconds}s`");
    sb.AppendLine($"- Request timeout: `{report.RequestTimeoutSeconds}s`");
    sb.AppendLine($"- Readiness timeout: `{report.ReadinessTimeoutSeconds}s`");
    sb.AppendLine($"- Drain timeout: `{report.DrainTimeoutSeconds}s`");
    sb.AppendLine($"- Concurrency: `{string.Join(", ", report.Concurrency)}`");
    sb.AppendLine();
    sb.AppendLine("## Results");
    sb.AppendLine();
    sb.AppendLine(
        "| Operation | Target | Concurrency | Batch | RPS | Logical/s | p50 | p95 | p99 | CPU avg/max | MEM avg/max/end | Errors | Cache hit % |");
    sb.AppendLine("|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|");

    foreach (var r in report.Results)
    {
        sb.AppendLine(
            $"| {BenchmarkOperationExtensions.DisplayName(r.Operation)} | " +
            $"{r.Target} | " +
            $"{r.Concurrency} | " +
            $"{r.BatchSize} | " +
            $"{Number(r.RequestsPerSecond)} | " +
            $"{Number(r.LogicalRequestsPerSecond)} | " +
            $"{Number(r.P50Ms)} ms | " +
            $"{Number(r.P95Ms)} ms | " +
            $"{Number(r.P99Ms)} ms | " +
            $"{Number(r.CpuAveragePercent)}/{Number(r.CpuMaxPercent)}% | " +
            $"{Number(r.MemoryAverageMb)}/{Number(r.MemoryMaxMb)}/{Number(r.MemoryEndMb)} MB | " +
            $"{r.Errors} | " +
            $"{(r.CacheHitRate is { } hr ? Number(hr * 100) : "-")} |");
    }

    sb.AppendLine();
    sb.AppendLine("## Workloads");
    sb.AppendLine();
    sb.AppendLine(
        "**MutationWholeGraph** creates one Customer, one CustomerBankingRelationship, " +
        "one Contract and two Transactions in one GraphQL mutation. " +
        "The child foreign keys are resolved from the parent operation results by Foundgine.");
    sb.AppendLine();
    sb.AppendLine(
        "**QueryTop50** selects the first 50 customers and traverses " +
        "Customer -> CustomerBankingRelationship -> Contract -> Transaction.");
    sb.AppendLine();
    sb.AppendLine(
        "**QueryRepeatedPool** draws single-customer graph queries from a fixed, seeded pool with a Zipf-skewed " +
        "distribution. Each (customer, selection set) pair is a distinct provider-plan cache key, so pool size " +
        "and skew decide the hit rate. The cold and warm runs receive the same per-worker request sequence. " +
        "'Cache hit %' is read from the API's /stats endpoint for the measurement phase only.");
    sb.AppendLine();
    sb.AppendLine(
        "The Foundgine warm cache applies to the provider execution plan for the " +
        "read/query workload. Mutation plans are compiled per request because their " +
        "parameter values are intentionally dynamic.");
    sb.AppendLine();
    sb.AppendLine(
        "Each warm-up and measurement phase has a hard wall-clock boundary. " +
        "At phase expiry, new requests stop immediately and in-flight HTTP requests " +
        "are cancelled. Cancelled requests at the phase boundary are not counted as " +
        "errors or measured samples.");
    sb.AppendLine();
    sb.AppendLine(
        "Requests that exceed the explicit request timeout are counted as timeouts. " +
        "The benchmark no longer uses a 30-second HttpClient timeout to drain a phase.");

    return sb.ToString();
}
