using System;

namespace Foundgine.Core.Execution;

/// <summary>Client-visible cache metadata returned with an execution result.</summary>
public sealed record ResultCacheInfo(string Handle, bool FromCache, DateTimeOffset? CachedAt, DateTimeOffset HandleExpiresAt);
