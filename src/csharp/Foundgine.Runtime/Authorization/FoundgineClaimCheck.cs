namespace Foundgine.Runtime.Authorization;

/// <summary>
/// The outcome of checking one claim value against the format the authorization model declares for it.
/// </summary>
/// <param name="IsValid">True when the value satisfies every format the model declares for the claim.</param>
/// <param name="Reason">Why the value was rejected; null when valid.</param>
/// <param name="Value">
/// The parsed value: an array of the scope member's type (<c>int[]</c>, <c>long[]</c>, <c>Guid[]</c> or <c>string[]</c>) for a
/// scope claim, otherwise the original string. Null when invalid.
/// </param>
public sealed record ClaimCheck(bool IsValid, string? Reason, object? Value)
{
    internal static ClaimCheck Invalid(string reason) => new(false, reason, null);
}
