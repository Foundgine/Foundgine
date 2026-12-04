using System.Security.Cryptography;

namespace Foundgine.Core.Semantic.Security.Warrants;

public interface ISecurityWarrantKeyResolver
{
    RSA Resolve(string keyId);
}
