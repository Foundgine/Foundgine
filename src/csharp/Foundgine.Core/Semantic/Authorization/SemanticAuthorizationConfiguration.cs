using Foundgine.Core.Abstractions;

namespace Foundgine.Core.Semantic.Authorization;

/// <summary>Application-owned actor context consumed by configured semantic authorization rules.</summary>
public sealed record SemanticAuthorizationContext(
    string? TenantId = null,
    string? Role = null,
    IReadOnlyDictionary<string, string>? Claims = null)
{
    public IReadOnlyDictionary<string, string> SafeClaims => Claims ?? EmptyClaims.Instance;

    private sealed class EmptyClaims : Dictionary<string, string>
    {
        public static readonly EmptyClaims Instance = new();
    }
}
