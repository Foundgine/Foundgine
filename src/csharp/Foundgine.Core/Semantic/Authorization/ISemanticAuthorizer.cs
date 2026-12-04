using Foundgine.Core.Semantic.IR;

namespace Foundgine.Core.Semantic.Authorization;

/// <summary>
/// Authorizes a semantic operation against a contract and returns the evidence planning needs.
/// Core declares the contract only; Foundgine.Runtime supplies the implementation (<c>SemanticAuthorizer</c>).
/// </summary>
public interface ISemanticAuthorizer
{
    /// <summary>Returns the authorized operation together with its authorization evidence, or throws when denied.</summary>
    SemanticAuthorizationResult AuthorizeWithEvidence(SemanticContractSnapshot contract, SemanticOperation operation);
}
