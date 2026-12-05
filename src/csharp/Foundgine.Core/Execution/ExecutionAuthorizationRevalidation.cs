using Foundgine.Core.Semantic;
using Foundgine.Core.Semantic.Authorization;

namespace Foundgine.Core.Execution;

/// <summary>
/// Current authorization authority state observed immediately before provider execution.
/// A state change invalidates previously issued authorization evidence.
/// </summary>
public sealed record ExecutionAuthorizationAuthorityState(
    long Version,
    string Fingerprint,
    bool Allowed = true);

/// <summary>
/// Revalidates authorization at the final execution boundary. Implementations may
/// consult a database, distributed authority, cache, or another trusted control plane.
/// </summary>
public interface IExecutionAuthorizationRevalidator
{
    ValueTask ValidateAsync(
        SemanticContractSnapshot contract,
        SemanticAuthorizationEvidence evidence,
        ExecutionAuthorizationAuthorityState? currentAuthority,
        CancellationToken cancellationToken = default);
}
