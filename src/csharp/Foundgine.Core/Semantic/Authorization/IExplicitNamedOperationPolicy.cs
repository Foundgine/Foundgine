namespace Foundgine.Core.Semantic.Authorization;

/// <summary>
/// Marks a policy whose named-operation lookup grants an operation only when it was explicitly declared.
/// The default <see cref="ISemanticAuthorizationPolicy"/> lookup falls back to coarse Read access, so a policy
/// without this marker cannot authorize an export: read access would silently become export access.
/// </summary>
public interface IExplicitNamedOperationPolicy : ISemanticAuthorizationPolicy;
