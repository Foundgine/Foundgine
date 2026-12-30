using System.Security.Cryptography;
using System.Text.Json;

namespace Foundgine.Core.Execution;

/// <summary>Stable fingerprint of the complete provider-neutral execution IR.</summary>
internal static class ExecutionIRFingerprint
{
    public static string Create(ExecutionIR ir)
    {
        ArgumentNullException.ThrowIfNull(ir);
        var payload = JsonSerializer.Serialize(new
        {
            ir.Root,
            Security = ir.RequiredSecurityInvariants.Order(StringComparer.Ordinal),
            Contract = ir.AuthorizationBinding.ContractFingerprint,
            Authorization = ir.AuthorizationBinding.AuthorizationFingerprint
        });
        return Convert.ToHexString(SHA256.HashData(System.Text.Encoding.UTF8.GetBytes(payload))).ToLowerInvariant();
    }
}
