using System.Globalization;
using Foundgine.Core.Abstractions;

namespace Foundgine.Core.Execution.Security;

/// <summary>
/// The meaning of a row rule for code that evaluates it in process. It is three-valued like SQL: null means unknown,
/// and a row or value is allowed only when the rule is true. A missing value therefore never matches, not even another
/// missing value.
/// </summary>
public static class RowRuleEvaluator
{
    /// <summary><paramref name="resource"/> reads a row member by name; <paramref name="claim"/> reads a context value
    /// by path.</summary>
    public static bool? Evaluate(AuthorizationPredicate node, Func<string, object?> resource,
        Func<string, object?> claim) => Node(node, resource, claim);

    private static bool? Node(AuthorizationPredicate node, Func<string, object?> resource,
        Func<string, object?> claim) => node.Kind switch
    {
        // The lifted bool? operators implement SQL's three-valued AND, OR and NOT.
        AuthorizationPredicateKind.And => Node(node.Left!, resource, claim) & Node(node.Right!, resource, claim),
        AuthorizationPredicateKind.Or => Node(node.Left!, resource, claim) | Node(node.Right!, resource, claim),
        AuthorizationPredicateKind.Not => !Node(node.Left!, resource, claim),
        AuthorizationPredicateKind.Equal => Same(node, resource, claim),
        AuthorizationPredicateKind.NotEqual => !Same(node, resource, claim),
        _ => Operand(node, resource, claim) switch
        {
            Constant constant => AsBoolean(constant.Text),
            var value => AsBoolean(value)
        }
    };

    private static bool? AsBoolean(object? value) => value switch
    {
        bool b => b,
        "true" => true,
        "false" => false,
        _ => null
    };

    private sealed record Constant(string Text);

    private static object? Operand(AuthorizationPredicate node, Func<string, object?> resource,
        Func<string, object?> claim)
    {
        if (node.Kind == AuthorizationPredicateKind.Constant)
            return node.Value is null or "null" ? null : new Constant(node.Value);
        if (node.Kind != AuthorizationPredicateKind.MemberAccess) return null;
        return node.Left?.Kind switch
        {
            AuthorizationPredicateKind.ResourceParameter => resource(node.Name!),
            AuthorizationPredicateKind.ContextParameter => claim(node.Left.Name + "." + node.Name),
            _ => null
        };
    }

    private static bool? Same(AuthorizationPredicate node, Func<string, object?> resource,
        Func<string, object?> claim)
    {
        var left = Operand(node.Left!, resource, claim);
        var right = Operand(node.Right!, resource, claim);
        if (left is null || right is null) return null;
        if (left is Constant l) left = Typed(l.Text, right);
        if (left is null) return null;
        if (right is Constant r) right = Typed(r.Text, left);
        if (right is null) return null;

        if (IsNumber(left) && IsNumber(right))
        {
            try
            {
                return Convert.ToDecimal(left, CultureInfo.InvariantCulture) ==
                       Convert.ToDecimal(right, CultureInfo.InvariantCulture);
            }
            catch (OverflowException)
            {
                return null;
            }
        }

        if (left is Guid || right is Guid)
            return AsGuid(left) is { } a && AsGuid(right) is { } b ? a == b : null;

        if (left is string x && right is string y)
        {
            if (string.Equals(x, y, StringComparison.Ordinal)) return true;
            // Whether these differ depends on the database collation.
            return string.Equals(x.Trim(), y.Trim(), StringComparison.OrdinalIgnoreCase) ? null : false;
        }

        return left.GetType() == right.GetType() ? left.Equals(right) : null;
    }

    private static object? Typed(string text, object other) => other switch
    {
        Constant or string or Guid => text,
        bool => AsBoolean(text),
        _ when IsNumber(other) =>
            decimal.TryParse(text, NumberStyles.Number, CultureInfo.InvariantCulture, out var number) ? number : null,
        _ => null
    };

    private static bool IsNumber(object value) =>
        value is sbyte or byte or short or ushort or int or uint or long or ulong or float or double or decimal;

    private static Guid? AsGuid(object value) => value switch
    {
        Guid guid => guid,
        string text when Guid.TryParseExact(text, "D", out var parsed) => parsed,
        _ => null
    };
}
