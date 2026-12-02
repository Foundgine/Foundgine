using System.Globalization;
using System.Text;
using System.Text.Encodings.Web;
using System.Text.Json;
using Foundgine.Providers.Outbox;
using Foundgine.Runtime;

namespace Foundgine.Providers.Cache;

/// <summary>
/// Wire format of a result-cache invalidation on the transactional outbox (<c>foundgine-result-cache-invalidation-v1</c>).
/// Reflection free, and byte-compatible with the Java implementation (checked against
/// <c>src/conformance/result-cache-invalidation.json</c>):
/// <c>{"v":1,"eventId":"…","namespace":"…","origin":"…","originApplied":true,"occurredAt":"2026-12-03T00:00:00.0000000Z"}</c>.
/// <c>occurredAt</c> is written as a UTC instant with seven fractional digits; any ISO-8601 instant is accepted on read.
/// Unknown fields are ignored on read.
/// </summary>
public static class ResultCacheInvalidationMessages
{
    public const string Topic = "foundgine.result-cache.invalidated";
    public const int Version = 1;
    public const string DefaultTenantId = "foundgine-cache";

    /// <summary>Untrusted input from a broker: anything larger is refused before parsing.</summary>
    public const int MaxPayloadBytes = 2048;

    /// <summary>The outbox message id is the event id, so enqueueing the same event twice is idempotent.</summary>
    public static FoundgineOutboxMessage ToMessage(ResultCacheInvalidation invalidation, string tenantId = DefaultTenantId)
    {
        ArgumentNullException.ThrowIfNull(invalidation);
        ArgumentException.ThrowIfNullOrWhiteSpace(tenantId);
        return new FoundgineOutboxMessage(
            invalidation.EventId,
            tenantId,
            Topic,
            ToJson(invalidation),
            Key: invalidation.Namespace,
            CorrelationId: invalidation.EventId.ToString("D"),
            Headers: new Dictionary<string, string>
            {
                ["foundgine-cache-namespace"] = invalidation.Namespace,
                ["foundgine-content-version"] = Version.ToString(CultureInfo.InvariantCulture)
            },
            CreatedAt: invalidation.OccurredAt);
    }

    public static string ToJson(ResultCacheInvalidation invalidation)
    {
        ArgumentNullException.ThrowIfNull(invalidation);
        using var stream = new MemoryStream();
        using (var writer = new Utf8JsonWriter(stream, new JsonWriterOptions { Encoder = JavaScriptEncoder.UnsafeRelaxedJsonEscaping }))
        {
            writer.WriteStartObject();
            writer.WriteNumber("v", Version);
            writer.WriteString("eventId", invalidation.EventId.ToString("D"));
            writer.WriteString("namespace", invalidation.Namespace);
            writer.WriteString("origin", invalidation.OriginReplicaId);
            writer.WriteBoolean("originApplied", invalidation.OriginApplied);
            writer.WriteString("occurredAt", invalidation.OccurredAt.UtcDateTime.ToString(
                "yyyy-MM-dd'T'HH:mm:ss.fffffff'Z'", CultureInfo.InvariantCulture));
            writer.WriteEndObject();
        }
        return Encoding.UTF8.GetString(stream.ToArray());
    }

    /// <exception cref="FormatException">The payload is not a valid v1 invalidation. Never retry such a message.</exception>
    public static ResultCacheInvalidation Parse(string payloadJson)
    {
        if (string.IsNullOrWhiteSpace(payloadJson)) throw new FormatException("Empty cache invalidation payload.");
        if (Encoding.UTF8.GetByteCount(payloadJson) > MaxPayloadBytes)
            throw new FormatException("Cache invalidation payload is too large.");
        try
        {
            using var document = JsonDocument.Parse(payloadJson, new JsonDocumentOptions { MaxDepth = 4 });
            var root = document.RootElement;
            if (root.ValueKind != JsonValueKind.Object) throw new FormatException("Cache invalidation payload must be an object.");
            if (!root.TryGetProperty("v", out var v) || v.ValueKind != JsonValueKind.Number || !v.TryGetInt32(out var version) || version != Version)
                throw new FormatException("Unsupported cache invalidation version.");
            if (!Guid.TryParseExact(RequiredString(root, "eventId"), "D", out var id) || id == Guid.Empty)
                throw new FormatException("Invalid eventId.");
            var cacheNamespace = RequiredString(root, "namespace");
            var origin = RequiredString(root, "origin");
            if (string.IsNullOrWhiteSpace(cacheNamespace) || string.IsNullOrWhiteSpace(origin))
                throw new FormatException("namespace and origin must not be blank.");
            if (!root.TryGetProperty("originApplied", out var applied) ||
                applied.ValueKind is not (JsonValueKind.True or JsonValueKind.False))
                throw new FormatException("originApplied must be a boolean.");
            if (!DateTimeOffset.TryParse(RequiredString(root, "occurredAt"), CultureInfo.InvariantCulture,
                    DateTimeStyles.RoundtripKind, out var occurredAt))
                throw new FormatException("Invalid occurredAt.");
            return new ResultCacheInvalidation(id, cacheNamespace, origin, applied.GetBoolean(), occurredAt);
        }
        catch (JsonException e)
        {
            throw new FormatException("Malformed cache invalidation payload.", e);
        }
    }

    private static string RequiredString(JsonElement root, string name)
    {
        if (!root.TryGetProperty(name, out var value) || value.ValueKind != JsonValueKind.String)
            throw new FormatException($"Missing string field '{name}'.");
        return value.GetString()!;
    }
}

/// <summary>
/// Sends invalidations through the transactional outbox. The enqueue is idempotent by event id and the dispatcher
/// retries delivery with backoff, so a broker outage delays other replicas instead of losing the event.
/// </summary>
/// <remarks>The runtime publisher contract is synchronous; this adapter blocks on the outbox write (one insert).</remarks>
public sealed class OutboxResultCacheInvalidationPublisher : IResultCacheInvalidationPublisher
{
    private readonly IFoundgineGatewayOutbox _outbox;
    private readonly string _tenantId;

    public OutboxResultCacheInvalidationPublisher(IFoundgineGatewayOutbox outbox, string tenantId = ResultCacheInvalidationMessages.DefaultTenantId)
    {
        _outbox = outbox ?? throw new ArgumentNullException(nameof(outbox));
        ArgumentException.ThrowIfNullOrWhiteSpace(tenantId);
        _tenantId = tenantId;
    }

    public void Publish(ResultCacheInvalidation invalidation) =>
        _outbox.EnqueueAsync(ResultCacheInvalidationMessages.ToMessage(invalidation, _tenantId)).AsTask().GetAwaiter().GetResult();
}

/// <summary>
/// Receiving side: call <see cref="Handle"/> from the broker subscription of every replica. Idempotent (the cache
/// de-duplicates by event id). Throws when the event cannot be applied so the broker or outbox redelivers it.
/// </summary>
public sealed class ResultCacheInvalidationConsumer
{
    private readonly PropagatingResultCache _cache;

    public ResultCacheInvalidationConsumer(PropagatingResultCache cache) =>
        _cache = cache ?? throw new ArgumentNullException(nameof(cache));

    /// <returns>The outcome, or <c>null</c> when the message is for another topic.</returns>
    /// <exception cref="FormatException">Malformed payload; dead-letter it, retrying cannot help.</exception>
    public ResultCacheInvalidationOutcome? Handle(FoundgineOutboxMessage message)
    {
        ArgumentNullException.ThrowIfNull(message);
        if (!string.Equals(message.Topic, ResultCacheInvalidationMessages.Topic, StringComparison.Ordinal)) return null;
        return _cache.ApplyRemote(ResultCacheInvalidationMessages.Parse(message.PayloadJson));
    }
}
