using Foundgine.Core.Abstractions;
using Foundgine.Core.Execution;
using Foundgine.Extensions.GraphQL.HotChocolate;
using Foundgine.Core.Semantic;
using Foundgine.Core.Semantic.Results;
using Foundgine.Core.Semantic.Planning;

namespace Foundgine.CoffeeBeanery.BenchmarkApi;

internal static class GraphQLResultShaper
{
    /// <summary>The rows answering one root field; the caller places them under that field's response key.</summary>
    internal static object[] ShapeRoots(
        GraphQLQueryAdaptation adaptation,
        SemanticModel model,
        ExecutionResult execution,
        SemanticPlan plan)
    {
        var materialized = new ResultMaterializer(model).Materialize(plan, execution);
        return materialized.Roots
            .Select(root => ShapeNode(root, adaptation.Result))
            .ToArray();
    }

    private static object ShapeNode(SemanticResultNode node, GraphQLResultShape shape)
    {
        var result = new Dictionary<string, object?>(StringComparer.Ordinal);

        foreach (var field in shape.Fields)
        {
            if (field.Field is { } fieldId)
            {
                result[field.Alias] = node.Values.TryGetValue(fieldId, out var value) ? value : null;
                continue;
            }

            if (field.Relationship is { } relationshipId)
            {
                var children = node.Children.TryGetValue(relationshipId, out var list)
                    ? list
                    : [];
                var childShape = field.Children ?? new GraphQLResultShape([]);
                result[field.Alias] = children.Select(x => ShapeNode(x, childShape)).ToArray();
            }
        }

        return result;
    }
}
