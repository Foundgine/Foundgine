namespace Foundgine.Runtime;

/// <summary>
/// Supplies the correlation identifier for the current host request.
/// Transport adapters must obtain this value from trusted host context, never caller-controlled tool arguments.
/// </summary>
public interface IFoundgineCorrelationIdProvider
{
    /// <summary>Returns the current request correlation identifier, or null when the adapter should generate one.</summary>
    string? GetCurrentCorrelationId();
}
