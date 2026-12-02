using Foundgine.Core.Execution;
using Foundgine.Core.Semantic.Security.Execution;
using ExecutionContext = Foundgine.Core.Execution.ExecutionContext;

namespace Foundgine.Runtime;

/// <summary>
/// Re-runs a previously executed read by opaque handle. A handle is not a credential: every use re-authenticates
/// the caller, verifies and consumes a fresh warrant, re-resolves and re-authorizes the request and checks
/// revocation before any cached rows are served. An unknown, expired or foreign-authority handle fails with the
/// same generic denial.
/// </summary>
public interface IFoundgineResultHandles
{
    Task<ExecutionResult> ExecuteByHandleAsync(
        string handle,
        SecurityExecutionContext? security,
        ExecutionContext? context = null,
        CancellationToken cancellationToken = default);
}
