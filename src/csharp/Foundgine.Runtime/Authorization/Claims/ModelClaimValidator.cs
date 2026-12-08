using Foundgine.Runtime.Authorization;

namespace Foundgine.Runtime.Authorization.Claims;

/// <summary>
/// Validates one claim by the format the generated authorization model declares for it: the member type and value count
/// of a <c>ClaimScope</c>, or the pattern and length of a capability's evidence. The model is the only place those
/// formats are written, so this validator cannot disagree with what the policy enforces.
/// </summary>
public sealed class ModelClaimValidator(FoundgineAuthorizationModel model, string key) : IClaimValidator
{
    public string Key { get; } = key;

    public (bool Ok, string? Reason, object? Value) Validate(string rawValue)
    {
        var check = model.ValidateClaim(Key, rawValue);
        return check is null
            ? (false, "The authorization model declares no format for this claim.", null)
            : (check.IsValid, check.Reason, check.Value);
    }
}
