using Foundgine.Benchmarks.YamlModel;
using System.Text;
using System.Text.Json;
using Foundgine.CoffeeBeanery.BenchmarkApi;
using Foundgine.Core.Execution;
using Foundgine.Core.Execution.Mutation;
using Foundgine.Extensions.GraphQL.HotChocolate;
using Foundgine.Core.Semantic.Metadata;
using Foundgine.Core.Semantic.Planning;
using Foundgine.Core.Semantic.Planning.Mutation;
using Foundgine.Core.Semantic.Authorization;
using Foundgine.Runtime.Authorization;
using Foundgine.Core.Semantic.IR;
using Foundgine.Core.Semantic.Resolution;
using Foundgine.Providers.Storage.Sql;
using Foundgine.Providers.Storage.Sql.Mutation.Postgres;
using Foundgine.Providers.Redis;
using Foundgine.Runtime;
using StackExchange.Redis;
using Microsoft.AspNetCore.Authentication.JwtBearer;
using Microsoft.IdentityModel.Tokens;
using Npgsql;
using ExecutionContext = Foundgine.Core.Execution.ExecutionContext;

var builder = WebApplication.CreateBuilder(args);
var configuredConnectionString =
    builder.Configuration.GetConnectionString("BankingConnectionString")
    ?? throw new InvalidOperationException(
        "Connection string 'BankingConnectionString' is not configured.");
// The search path travels with the connection's startup packet, so no request pays a "SET search_path" round trip.
var connectionString = new NpgsqlConnectionStringBuilder(configuredConnectionString)
{
    SearchPath = "\"Banking\",\"Lending\",\"Accounting\""
}.ConnectionString;

// A replica limited to one CPU starts with one worker thread; the mutation path and Npgsql pool still have
// synchronous parts, and waiting for the pool to grow shows up as multi-second tail latency.
var minThreads = builder.Configuration.GetValue("ThreadPool:MinThreads", 32);
ThreadPool.GetMinThreads(out var workerThreads, out var ioThreads);
ThreadPool.SetMinThreads(Math.Max(workerThreads, minThreads), Math.Max(ioThreads, minThreads));

// Batches: a document may carry any number of aliased root fields up to MaxBatchSize. HotChocolate's default limit of
// 2048 fields per document is too small for a few hundred of them.
var maxBatchSize = builder.Configuration.GetValue("GraphQL:MaxBatchSize", 1000);
var parserOptions = new HotChocolate.Language.ParserOptions(
    maxAllowedFields: builder.Configuration.GetValue("GraphQL:MaxAllowedFields", 50_000));
var maxRequestBytes = builder.Configuration.GetValue("GraphQL:MaxRequestBytes", 4 * 1024 * 1024);

// The Foundgine arm is the YAML contract (codegen/input/coffee-beanery): entities, fields, relationships and tables come
// from the YAML; the bridge only turns them into the metadata the SQL layer executes.
var yaml = CoffeeBeaneryYaml.Load();
var metadata = CoffeeBeaneryYaml.BuildRegistry(yaml);
var model = metadata.Discover();
// The harness compares execution, not tenant authorization; the YAML declares no authorization for this sample.
var policy = CoffeeBeaneryYaml.CreatePolicy();
var contract = model.Freeze().CreateSnapshot();
var resolver = new SemanticRequestResolver(contract);
var authorizer = new SemanticAuthorizer(policy);
var planner = new Planner();
// Child relationships are LEFT JOINs: a customer without relationships/contracts/transactions must still come back
// (with empty child lists). The default INNER JOIN drops such customers.
var compiler = new SqlCompiler(metadata, new SqlCompilerOptions { OptionalChildRelationships = true });

// ---- Caches -------------------------------------------------------------------------------------------------------
// Modes (the {mode} segment of /graphql/{mode}):
//   cold   no cache at all
//   warm   provider-plan cache (process-local)
//   local  warm + process-local result cache (each replica has its own copy)
//   shared warm + Redis result cache shared by every replica
// "local" and "shared" differ ONLY in where cached rows live, which is what the scale-out experiment isolates.
var caches = new BenchmarkCaches();

var redisConnectionString = builder.Configuration["Redis:ConnectionString"]
                            ?? Environment.GetEnvironmentVariable("REDIS_CONNECTION_STRING");
IConnectionMultiplexer? redis = null;
RedisResultCache? sharedResultCache = null;
if (!string.IsNullOrWhiteSpace(redisConnectionString))
{
    redis = await ConnectionMultiplexer.ConnectAsync(redisConnectionString);
    sharedResultCache = new RedisResultCache(
        new StackExchangeScriptBackend(redis),
        new ExecutionResultJsonCodec(),
        builder.Configuration["ResultCache:KeyPrefix"] ?? "{coffeebeanery:result-cache}:");
    CacheStats.UseRedis(redis);
}

var resultCacheTtl = TimeSpan.FromSeconds(builder.Configuration.GetValue("ResultCache:TtlSeconds", 30));
// FoundgineOptions.ResultCacheMaxRows defaults to 1000, which a top-50 whole-graph result exceeds, so the benchmark
// raises it. Anything larger is counted as "skipped" in /stats instead of silently never caching.
var resultCacheMaxRows = builder.Configuration.GetValue("ResultCache:MaxRows", 200_000);

var queryAdapter = new HotChocolateSemanticAdapter(model) { ParserOptions = parserOptions };
var mutationAdapter = new HotChocolateMutationAdapter(model, metadata) { ParserOptions = parserOptions };
var mutationPlanner = new MutationPlanner(metadata);
var mutationAuthorizer = new MutationAuthorizer(metadata, policy);
var mutationMaterializer = new MutationResultMaterializer(model);

// Keycloak bearer validation, identical to the Hot Chocolate arm: the same issuer and audience of the SAME Keycloak instance
// (compose/keycloak.yml, realm coffeebeanery). Unset Keycloak:Authority keeps the host anonymous, as before. Both arms do the
// same per-request token work (signature, expiry, issuer, audience); semantic grants remain the explicit benchmark role above.
var keycloakAuthority = builder.Configuration["Keycloak:Authority"];
var authEnabled = !string.IsNullOrWhiteSpace(keycloakAuthority);
if (authEnabled)
{
    var keycloakAudience = builder.Configuration["Keycloak:Audience"] ?? "coffeebeanery-api";
    builder.Services.AddAuthentication(JwtBearerDefaults.AuthenticationScheme).AddJwtBearer(o =>
    {
        o.Authority = keycloakAuthority;
        o.RequireHttpsMetadata = builder.Configuration.GetValue("Keycloak:RequireHttpsMetadata", true);
        o.TokenValidationParameters = new TokenValidationParameters
        {
            ValidateIssuer = true,
            ValidIssuer = keycloakAuthority,
            ValidateAudience = true,
            ValidAudience = keycloakAudience,
            ValidateLifetime = true,
            ValidateIssuerSigningKey = true,
            NameClaimType = "preferred_username"
        };
    });
    builder.Services.AddAuthorization();
}

var app = builder.Build();
if (redis is not null)
    EpochWatcher.Start(redis, caches, app.Lifetime.ApplicationStopping);

// Lets the load generator prove that traffic really spreads over the replicas.
app.Use(async (context, next) =>
{
    context.Response.Headers["X-Foundgine-Instance"] = Environment.MachineName;
    await next();
});

IResultCache? ResultCacheFor(string mode) => mode switch
{
    "shared" => sharedResultCache,
    "local" => caches.LocalResultCache,
    _ => null
};

// Starts the result-cache read BEFORE authentication, so the network wait overlaps token validation and
// authorization instead of following them. It is speculative only: it happens for a request body that an authorized
// caller already ran, and the endpoint uses the rows only if this caller passes authentication and authorization and
// arrives at exactly the same result keys. Switch off with ResultCache:Prefetch=false to measure the difference.
if (builder.Configuration.GetValue("ResultCache:Prefetch", true))
{
    app.Use(async (context, next) =>
    {
        if (HttpMethods.IsPost(context.Request.Method) &&
            context.Request.Path.StartsWithSegments("/graphql", out var rest) &&
            rest.Value?.Trim('/').ToLowerInvariant() is ("local" or "shared") and var mode &&
            (!authEnabled || context.Request.Headers.ContainsKey("Authorization")) &&
            ResultCacheFor(mode) is { } cache)
        {
            var body = await ReadBodyAsync(context, maxRequestBytes);
            if (body is not null && caches.Prefetcher.TryBegin(cache, mode + "\n" + body) is { } prefetch)
                context.Items[typeof(ResultCachePrefetch)] = prefetch;
        }

        await next();
    });
}

if (authEnabled)
{
    app.UseAuthentication();
    app.UseAuthorization();
}

var graphQl = app.MapPost("/graphql/{mode}", async (
    string mode,
    HttpContext http,
    CancellationToken cancellationToken) =>
{
    mode = mode.ToLowerInvariant();
    if (mode is not ("cold" or "warm" or "local" or "shared"))
        return Results.BadRequest(new { error = "Mode must be 'cold', 'warm', 'local' or 'shared'." });

    if (mode == "shared" && sharedResultCache is null)
        return Results.BadRequest(new { error = "Mode 'shared' needs Redis:ConnectionString / REDIS_CONNECTION_STRING." });

    // The result cache this request may use (null for cold / warm).
    var resultCache = ResultCacheFor(mode);

    string? operationName = null;
    try
    {
        var body = await ReadBodyAsync(http, maxRequestBytes);
        if (body is null)
            return Results.StatusCode(StatusCodes.Status413PayloadTooLarge);

        var documentKey = mode + "\n" + body;
        PreparedQuery[]? queries = null;
        if (mode != "cold" && caches.Documents.TryGet(documentKey, out var known))
            queries = known;

        if (queries is null)
        {
            var request = JsonSerializer.Deserialize<GraphQLRequest>(body, JsonSerializerOptions.Web);
            if (string.IsNullOrWhiteSpace(request?.Query))
                return Results.BadRequest(new { error = "The request body needs a 'query'." });
            operationName = request.OperationName;

            if (request.Query.TrimStart().StartsWith("mutation", StringComparison.OrdinalIgnoreCase))
            {
                // Always goes through the batch-capable adapter path now: a document with one
                // unaliased root field comes back as a single-item list (see
                // HotChocolateMutationAdapter.AdaptBatchWithResultShape), so this one path
                // handles both the plain single-mutation request and a real N-item batch
                // (multiple aliased root fields in one document) without a separate branch.
                var items = mutationAdapter.AdaptBatchWithResultShape(
                    request.Query,
                    request.Variables,
                    request.OperationName);
                if (items.Count > maxBatchSize)
                    return Results.BadRequest(new { error = $"Batch of {items.Count} exceeds the limit of {maxBatchSize}." });

                var plan = mutationPlanner.Plan(items.Select(i => i.Adaptation.Intent).ToArray());
                mutationAuthorizer.Authorize(plan);

                await using var connection = new NpgsqlConnection(connectionString);
                await connection.OpenAsync(cancellationToken);

                // Batches into ONE PostgreSQL statement via unnest() CTEs when the
                // batch shape allows it, and falls back to the sequential
                // SqlMutationCompiler/SqlMutationExecutionProvider path
                // automatically otherwise - the mutation never fails just because
                // it couldn't be batched.
                var result = new PostgresBatchedMutationExecutionProvider(connection, metadata)
                    .ExecuteBatch(
                        ExecutionMutationIRCompiler.Compile(plan),
                        new ExecutionContext());

                // Any write makes cached rows stale. The engine's cache only offers InvalidateAll (no per-entity
                // invalidation), so every successful mutation drops this mode's result cache.
                if (resultCache is not null)
                {
                    try { resultCache.InvalidateAll(); }
                    catch (Exception ex) { CacheStats.RecordResultError(); app.Logger.LogWarning(ex, "Result cache invalidation failed."); }
                }

                var materializedItems = mutationMaterializer.MaterializeBatch(
                    items.Select(i => (i.ResultKey, i.Adaptation.Intent)).ToArray(),
                    result);

                var data = new Dictionary<string, object?>();
                var adaptationByKey = items.ToDictionary(i => i.ResultKey, i => i.Adaptation, StringComparer.Ordinal);
                foreach (var (key, materialized) in materializedItems)
                {
                    var itemAdaptation = adaptationByKey[key];
                    var root = materialized.Roots.FirstOrDefault();
                    data[key] = root is null
                        ? null
                        : GraphQLMutationResultShaper.ShapeRoot(materialized, itemAdaptation.ResultShape);
                }

                return Results.Json(new Dictionary<string, object?> { ["data"] = data });
            }

            var prepared = queryAdapter.AdaptQueryBatchWithResultShape(
                request.Query, request.Variables, request.OperationName);
            if (prepared.Count > maxBatchSize)
                return Results.BadRequest(new { error = $"Batch of {prepared.Count} exceeds the limit of {maxBatchSize}." });

            queries = prepared.Select(item => new PreparedQuery(
                    item.ResponseKey,
                    item.Adaptation,
                    SemanticOperationCompiler.Compile(resolver.Resolve(item.Adaptation.Request))))
                .ToArray();
            if (mode != "cold")
                caches.Documents.Add(documentKey, queries);
        }

        // Authorization and planning run for every request and every root field, cached document or not.
        var plans = queries
            .Select(q => planner.Plan(contract, authorizer.AuthorizeWithEvidence(contract, q.Operation)))
            .ToArray();
        CacheStats.RecordRequest(plans.Length);

        // The key is the exact authorized plan including pagination values (SemanticPlanFingerprint.Create). Fields of
        // one batch that ask for the same thing share a key, so each distinct query is read and executed once.
        var keys = resultCache is null
            ? Enumerable.Range(0, plans.Length).Select(i => i.ToString()).ToArray()
            : plans.Select(p => "coffeebeanery|" + SemanticPlanFingerprint.Create(p)).ToArray();
        var slots = new int[plans.Length];                 // root field -> distinct key
        var distinctKeys = new List<string>(plans.Length);
        var distinctPlans = new List<Foundgine.Core.Semantic.Planning.SemanticPlan>(plans.Length);
        var slotByKey = new Dictionary<string, int>(plans.Length, StringComparer.Ordinal);
        for (var i = 0; i < plans.Length; i++)
        {
            if (!slotByKey.TryGetValue(keys[i], out var slot))
            {
                slot = distinctKeys.Count;
                slotByKey.Add(keys[i], slot);
                distinctKeys.Add(keys[i]);
                distinctPlans.Add(plans[i]);
            }

            slots[i] = slot;
        }

        var executions = new ExecutionResult?[distinctKeys.Count];
        var generation = 0L;
        var mayStore = false;
        if (resultCache is not null)
        {
            // One round trip for the whole batch; reuses the speculative read when it asked for exactly these keys.
            try
            {
                var (lookup, reused) = await ResultCachePrefetch.ResolveAsync(
                    http.Items[typeof(ResultCachePrefetch)] as ResultCachePrefetch,
                    resultCache, distinctKeys, cancellationToken);
                if (reused) CacheStats.RecordPrefetchReused();
                for (var i = 0; i < executions.Length; i++)
                    executions[i] = lookup.Results[i]?.Result;
                generation = lookup.Generation;
                mayStore = true;
            }
            catch (Exception ex) when (ex is not OperationCanceledException)
            {
                // A cache outage must not fail the request, but it must be visible in the numbers.
                CacheStats.RecordResultError();
                app.Logger.LogWarning(ex, "Result cache lookup failed; reading from PostgreSQL.");
            }

            caches.Prefetcher.Remember(documentKey, distinctKeys);
            var hits = slots.Count(slot => executions[slot] is not null);
            CacheStats.RecordResultHit(hits);
            CacheStats.RecordResultMiss(slots.Length - hits);
        }

        // PostgreSQL is only touched when something is missing: a fully cached request opens no connection.
        if (Array.IndexOf(executions, null) >= 0)
        {
            var planCache = mode == "cold"
                ? (IProviderPlanCache)NoOpProviderPlanCache.Instance
                : caches.PlanCache;
            var fresh = new List<ResultCacheEntry>();

            await using (var connection = new NpgsqlConnection(connectionString))
            {
                await connection.OpenAsync(cancellationToken);
                var sqlProvider = new SqlExecutionProvider(connection);

                for (var i = 0; i < executions.Length; i++)
                {
                    if (executions[i] is not null) continue;
                    var plan = distinctPlans[i];
                    var providerPlan = planCache.GetOrAdd(
                        SemanticPlanFingerprint.CreateShapeKey(plan),
                        () =>
                        {
                            // The factory only runs on a miss (single-flight), so this is the true compile count.
                            CacheStats.RecordMiss();
                            return compiler.Compile(plan);
                        });
                    var execution = await sqlProvider.ExecuteAsync(
                        providerPlan, BuildExecutionContext(plan), cancellationToken);
                    executions[i] = execution;

                    if (resultCache is null) continue;
                    if (execution.Rows.Count > resultCacheMaxRows)
                        CacheStats.RecordResultSkipped();
                    else // Evidence describes one execution (plan text, timing); it is not cached data.
                        fresh.Add(new ResultCacheEntry(distinctKeys[i],
                            execution with { Evidence = null, Receipt = null, Cache = null }));
                }
            } // the connection goes back to the pool before the cache write

            if (mayStore && fresh.Count > 0)
            {
                try
                {
                    await resultCache!.StoreBatchAsync(fresh, resultCacheTtl, generation, cancellationToken);
                }
                catch (NotSupportedException)
                {
                    CacheStats.RecordResultSkipped();
                }
                catch (Exception ex) when (ex is not OperationCanceledException)
                {
                    CacheStats.RecordResultError();
                    app.Logger.LogWarning(ex, "Result cache store failed.");
                }
            }
        }

        var response = new Dictionary<string, object?>(queries.Length, StringComparer.Ordinal);
        for (var i = 0; i < queries.Length; i++)
            response[queries[i].ResponseKey] = GraphQLResultShaper.ShapeRoots(
                queries[i].Adaptation, model, executions[slots[i]]!, plans[i]);

        return Results.Json(new Dictionary<string, object?> { ["data"] = response });
    }
    catch (Exception ex)
    {
        app.Logger.LogError(
            ex,
            "GraphQL request failed. Mode={Mode}, OperationName={OperationName}",
            mode,
            operationName);

        return Results.Json(
            new
            {
                errors = new[]
                {
                    new
                    {
                        message = ex.Message
                    }
                }
            },
            statusCode: 400);
    }
});
if (authEnabled) graphQl.RequireAuthorization();

app.MapGet("/health", () => Results.Ok(new { status = "ok" }));

// Provider-plan cache statistics for the repeated-query benchmark. Not behind authorization (like /health):
// it exposes only counters. clearCache=true swaps in an empty warm cache so each measurement can start from the
// same state; it affects the warm arm only (cold mode never reads the cache).
app.MapGet("/stats", () => Results.Json(CacheStats.Snapshot()));
app.MapPost("/stats/reset", (bool? clearCache) =>
{
    CacheStats.Reset();
    if (clearCache == true)
    {
        caches.Clear();
        if (redis is not null)
        {
            // Empties the shared result cache (generation bump) and tells every other replica to drop its
            // process-local caches (they notice within ~200 ms).
            sharedResultCache!.InvalidateAll();
            EpochWatcher.Bump(redis);
        }
    }

    return Results.Ok(new { reset = true, cacheCleared = clearCache == true, aggregated = redis is not null });
});
app.MapGet("/health/ready", async (CancellationToken cancellationToken) =>
{
    try
    {
        await using var connection = new NpgsqlConnection(connectionString);
        await connection.OpenAsync(cancellationToken);
        if (redis is not null)
            await redis.GetDatabase().PingAsync();
        return Results.Ok(new { status = "ready", modelSource = "yaml", yamlFingerprint = yaml.Fingerprint });
    }
    catch (Exception ex)
    {
        return Results.Problem(
            title: "Database is not ready.",
            detail: ex.Message,
            statusCode: StatusCodes.Status503ServiceUnavailable);
    }
});
app.Run();

static ExecutionContext BuildExecutionContext(Foundgine.Core.Semantic.Planning.SemanticPlan plan)
{
    var options = plan.Root.QueryOptions;
    if (options?.Limit is null && options?.Offset is null)
        return new ExecutionContext();

    var values = new Dictionary<string, object?>(StringComparer.Ordinal);
    if (options.Limit is { } limit)
        values[Foundgine.Core.Execution.ExecutionContextKeys.PaginationLimit] =
            limit + (options.After is not null ? 1 : 0);
    if (options.Offset is { } offset)
        values[Foundgine.Core.Execution.ExecutionContextKeys.PaginationOffset] = offset;
    values[Foundgine.Core.Execution.ExecutionContextKeys.PaginationHasCursor] = options.After is not null;

    return new ExecutionContext(values);
}

// The raw request body, read once and shared by the prefetch middleware and the endpoint. Null when it is too large.
static async Task<string?> ReadBodyAsync(HttpContext context, int maxBytes)
{
    if (context.Items.TryGetValue("graphql.body", out var cached))
        return (string?)cached;

    string? body = null;
    if (!(context.Request.ContentLength > maxBytes))
    {
        using var buffer = new MemoryStream();
        var chunk = new byte[16 * 1024];
        int read;
        while (buffer.Length <= maxBytes &&
               (read = await context.Request.Body.ReadAsync(chunk, context.RequestAborted)) > 0)
            buffer.Write(chunk, 0, read);
        if (buffer.Length <= maxBytes)
            body = Encoding.UTF8.GetString(buffer.GetBuffer(), 0, (int)buffer.Length);
    }

    context.Items["graphql.body"] = body;
    return body;
}

internal sealed record GraphQLRequest(
    string Query,
    Dictionary<string, object?>? Variables = null,
    string? OperationName = null);

internal sealed class NoOpProviderPlanCache : IProviderPlanCache
{
    internal static readonly NoOpProviderPlanCache Instance = new();

    public bool TryGet(string key, out ProviderPlan plan)
    {
        plan = null!;
        return false;
    }

    public void Set(string key, ProviderPlan plan)
    {
    }
}
