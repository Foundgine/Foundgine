using System.Linq.Expressions;
using System.Reflection;

namespace Foundgine.Stitching;

/// <summary>A property or field selected by a configuration lambda such as <c>x =&gt; x.Name</c>.</summary>
internal readonly record struct MemberRef(string Name, Type Type);

/// <summary>
/// Reads member selections out of configuration lambdas. Same technique as the reference: only the member name and the
/// declared type are read; the lambda is never compiled or invoked, so it stays trim/AOT friendly.
/// </summary>
internal static class ConfigurationExpression
{
    public static MemberRef Member<TSource>(Expression<Func<TSource, object?>> selector)
    {
        ArgumentNullException.ThrowIfNull(selector);

        return TryMember(selector.Body, selector.Parameters[0])
               ?? throw new ArgumentException(
                   $"Expression '{selector}' must select a single property or field of {typeof(TSource).Name}, for example x => x.Name.",
                   nameof(selector));
    }

    private static MemberRef? TryMember(Expression expression, ParameterExpression parameter)
    {
        if (Unwrap(expression) is MemberExpression { Expression: ParameterExpression owner } member && owner == parameter)
        {
            var type = member.Member switch
            {
                PropertyInfo property => property.PropertyType,
                FieldInfo field => field.FieldType,
                _ => null
            };

            if (type is not null)
                return new MemberRef(member.Member.Name, type);
        }

        return null;
    }

    private static Expression Unwrap(Expression expression)
    {
        while (expression is UnaryExpression { NodeType: ExpressionType.Convert or ExpressionType.ConvertChecked } unary)
            expression = unary.Operand;

        return expression;
    }
}
