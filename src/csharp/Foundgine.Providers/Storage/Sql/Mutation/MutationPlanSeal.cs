using System.Collections;
using System.Globalization;
using System.Security.Cryptography;
using System.Text;
using Foundgine.Core.Abstractions;
using Foundgine.Core.Execution.Mutation;
using Foundgine.Providers.Storage.Sql.Query;

namespace Foundgine.Providers.Storage.Sql.Mutation;

/// <summary>
/// A digest of what a compiled plan sends to the database and checks before doing so. Executors recompute it, so a
/// plan changed after compilation (including an array inside a parameter) is not run. It detects accidental or careless
/// changes; it is not a signature. Objects other than collections are compared by their string form.
/// </summary>
internal static class MutationPlanSeal
{
    public static string Of(params object?[] parts)
    {
        var text = new StringBuilder();
        foreach (var part in parts) Write(text, part);
        return Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(text.ToString())));
    }

    public static void Require(string? seal, string actual)
    {
        if (!string.Equals(seal, actual, StringComparison.Ordinal))
            throw new MutationNotAppliedException(
                "The mutation plan does not match its seal, so it was not executed.");
    }

    private static void Write(StringBuilder text, object? value)
    {
        switch (value)
        {
            case null:
                text.Append("n;");
                break;
            case string s:
                // Length-prefixed, so adjacent values cannot run into each other.
                text.Append('s').Append(s.Length).Append(':').Append(s);
                break;
            case Type type:
                Write(text, type.FullName);
                break;
            case SqlParameterBinding p:
                Write(text, new object?[] { p.Name, p.Value, p.Source?.ToString(), p.ContextPath, p.ClrType });
                break;
            case MutationReturnBinding r:
                Write(text, new object?[] { r.FieldId, r.ResultName });
                break;
            case NewValueCheck c:
                Write(text, new object?[]
                {
                    c.Entity, c.Rule, c.Insert, c.Assigned.OrderBy(x => x, StringComparer.Ordinal).ToArray(),
                    c.Literals.OrderBy(x => x.Key, StringComparer.Ordinal)
                        .Select(x => new[] { x.Key, x.Value }).ToArray()
                });
                break;
            case AuthorizationPredicate a:
                Write(text, new object?[] { a.Kind.ToString(), a.Name, a.Value, a.Left, a.Right });
                break;
            case BatchedGroupMeta g:
                Write(text, new object?[]
                {
                    g.GroupId, g.OperationIndexesByOrdinal, g.IsOrdinalAddressable,
                    g.ReturnedFieldTypes.OrderBy(x => x.Key.ToString(), StringComparer.Ordinal)
                        .Select(x => new object?[] { x.Key, x.Value }).ToArray()
                });
                break;
            case IEnumerable items:
                text.Append('[');
                foreach (var item in items) Write(text, item);
                text.Append(']');
                break;
            default:
                Write(text, value.GetType().FullName);
                Write(text, value is DateTime or DateTimeOffset or TimeOnly or TimeSpan
                    ? ((IFormattable)value).ToString(value is TimeSpan ? "c" : "O", CultureInfo.InvariantCulture)
                    : Convert.ToString(value, CultureInfo.InvariantCulture));
                break;
        }
    }
}
