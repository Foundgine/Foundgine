using System.Collections;
using System.Globalization;
using System.Security.Cryptography;
using System.Text;
using Foundgine.Core.Abstractions;
using Foundgine.Core.Semantic.Planning;
using Foundgine.Core.Semantic.Query;

namespace Foundgine.Core.Execution;

/// <summary>A field read by a filter or ordering, reached from a node through <paramref name="Path"/>.
/// A null field means the related rows themselves are read, as by a count.</summary>
public sealed record ManifestRead(IReadOnlyList<RelationshipId> Path, FieldId? Field);

/// <summary>What one execution node may return, read and traverse, and under which rules.</summary>
public sealed record ManifestNode(
    int Id,
    int? ParentId,
    ExecutionOperation Operation,
    EntityId EntityId,
    RelationshipId? ViaRelationship,
    ConnectionId? ViaConnection,
    IReadOnlyList<FieldId> Fields,
    AuthorizationPredicate? RowRule,
    SemanticFilterExpression? Filter,
    IReadOnlyList<ManifestRead> Reads,
    IReadOnlyList<RelatedRowAuthorization> RelatedRules,
    IReadOnlyList<SemanticOrderTerm> Order,
    int? Limit,
    int? Offset,
    bool Continuation);

/// <summary>
/// The authority of one operation, derived only from the authorized Execution IR and independent of any provider
/// technology. Paging and ordering direction are not authority and are left out; the Execution IR covers them.
/// The fingerprint is the same in C# and Java. It is a consistency digest, not a signature.
/// </summary>
public sealed class ExecutionManifest
{
    private ExecutionManifest(IReadOnlyList<ManifestNode> nodes, IReadOnlyList<string> invariants,
        string contract, string authorization)
    {
        Nodes = nodes;
        RequiredSecurityInvariants = invariants;
        ContractFingerprint = contract;
        AuthorizationFingerprint = authorization;
        Fingerprint = ComputeFingerprint();
    }

    public IReadOnlyList<ManifestNode> Nodes { get; }
    public IReadOnlyList<string> RequiredSecurityInvariants { get; }
    public string ContractFingerprint { get; }
    public string AuthorizationFingerprint { get; }
    public string Fingerprint { get; }

    /// <summary>Refuses an IR that traverses a relationship without a recorded rule or holds anything unknown.</summary>
    public static ExecutionManifest From(ExecutionIR ir)
    {
        ArgumentNullException.ThrowIfNull(ir);
        var nodes = new List<ManifestNode>();
        Add(ir.Root, null, nodes);
        return new ExecutionManifest(nodes.AsReadOnly(),
            ir.RequiredSecurityInvariants.Distinct(StringComparer.Ordinal).Order(StringComparer.Ordinal).ToArray(),
            ir.AuthorizationBinding.ContractFingerprint,
            ir.AuthorizationBinding.AuthorizationFingerprint);
    }

    private static void Add(ExecutionIRNode node, int? parent, List<ManifestNode> nodes)
    {
        if (nodes.Any(x => x.Id == node.Id))
            throw new InvalidOperationException($"Execution node id {node.Id} is used twice.");

        var reads = new Dictionary<string, ManifestRead>(StringComparer.Ordinal);
        var options = node.QueryOptions;
        if (options?.Filter is { } filter) Collect(filter, [], reads);
        foreach (var term in options?.EffectiveOrder ?? [])
        {
            var path = term.EffectivePath.ToArray();
            // Ordering by a count reads rows, not the named field.
            Read(reads, path, term.Aggregate == SemanticOrderAggregate.Count ? null : term.Field);
        }

        var rules = (options?.RelatedAuthorization ?? []).OrderBy(x => x.Relationship.Value).ToArray();
        foreach (var hop in reads.Values.SelectMany(x => x.Path))
            if (rules.All(x => x.Relationship != hop))
                throw new InvalidOperationException(
                    $"Relationship '{hop.Value}' is read without a recorded authorization rule.");

        nodes.Add(new ManifestNode(node.Id, parent, node.Operation, node.EntityId, node.ViaRelationship,
            node.ViaConnection, node.Fields.Distinct().OrderBy(x => x.Value).ToArray(), node.Authorization,
            options?.Filter, reads.OrderBy(x => x.Key, StringComparer.Ordinal).Select(x => x.Value).ToArray(),
            rules, (options?.EffectiveOrder ?? []).ToArray(), options?.Limit, options?.Offset,
            options?.After is not null));
        foreach (var child in node.Children) Add(child, node.Id, nodes);
    }

    private static void Collect(SemanticFilterExpression filter, RelationshipId[] path,
        Dictionary<string, ManifestRead> reads)
    {
        switch (filter)
        {
            case SemanticFieldFilter field:
                Read(reads, path, field.Field);
                break;
            case SemanticAndFilter and:
                foreach (var part in and.Expressions) Collect(part, path, reads);
                break;
            case SemanticOrFilter or:
                foreach (var part in or.Expressions) Collect(part, path, reads);
                break;
            case SemanticRelationshipFilter related:
                RelationshipId[] next = [.. path, related.Relationship];
                Read(reads, next, null);
                Collect(related.Predicate, next, reads);
                break;
            case SemanticAggregateFilter aggregate:
                RelationshipId[] target = [.. path, aggregate.Relationship];
                Read(reads, target, aggregate.Field);
                if (aggregate.Predicate is not null) Collect(aggregate.Predicate, target, reads);
                break;
            default:
                throw new NotSupportedException($"Unknown filter '{filter.GetType().Name}'.");
        }
    }

    private static void Read(Dictionary<string, ManifestRead> reads, RelationshipId[] path, FieldId? field) =>
        reads[string.Join(".", path.Select(x => Number(x.Value))) + ":" +
              (field is { } f ? Number(f.Value) : "-")] = new ManifestRead(path, field);

    private static string Number(IFormattable value) => value.ToString(null, CultureInfo.InvariantCulture);

    // Canonical text, mirrored line for line in ExecutionManifest.java. Enums are written as ordinals.
    private string ComputeFingerprint()
    {
        var b = new StringBuilder("foundgine-execution-manifest-v2");
        Text(b, ContractFingerprint);
        Text(b, AuthorizationFingerprint);
        foreach (var invariant in RequiredSecurityInvariants) Text(b, invariant);
        foreach (var n in Nodes)
        {
            b.Append("|node:").Append(n.Id).Append(',').Append(n.ParentId?.ToString(CultureInfo.InvariantCulture) ?? "-")
                .Append(',').Append((int)n.Operation).Append(',').Append(Number(n.EntityId.Value)).Append(',')
                .Append(n.ViaRelationship is { } r ? Number(r.Value) : "-").Append(',')
                .Append(n.ViaConnection is { } c ? Number(c.Value) : "-");
            b.Append("|fields:");
            foreach (var field in n.Fields) b.Append(Number(field.Value)).Append(',');
            b.Append("|rule:");
            Predicate(b, n.RowRule);
            b.Append("|filter:");
            Filter(b, n.Filter);
            b.Append("|reads:");
            foreach (var read in n.Reads)
            {
                foreach (var hop in read.Path) b.Append(Number(hop.Value)).Append('.');
                b.Append(':').Append(read.Field is { } f ? Number(f.Value) : "-").Append(',');
            }

            b.Append("|order:");
            foreach (var term in n.Order)
            {
                foreach (var hop in term.EffectivePath) b.Append(Number(hop.Value)).Append('.');
                b.Append(':').Append(Number(term.Field.Value)).Append(':').Append((int)term.Direction).Append(':')
                    .Append((int)term.Aggregate).Append(',');
            }

            b.Append("|page:").Append(n.Limit?.ToString(CultureInfo.InvariantCulture) ?? "-").Append(',')
                .Append(n.Offset?.ToString(CultureInfo.InvariantCulture) ?? "-").Append(',')
                .Append(n.Continuation ? '1' : '0');
            b.Append("|related:");
            foreach (var related in n.RelatedRules)
            {
                b.Append(Number(related.Relationship.Value)).Append('=');
                Predicate(b, related.Predicate);
                b.Append(',');
            }
        }

        return Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(b.ToString()))).ToLowerInvariant();
    }

    internal static void Text(StringBuilder b, string? value)
    {
        if (value is null) b.Append("|-");
        else b.Append('|').Append(value.Length).Append(':').Append(value);
    }

    internal static void Predicate(StringBuilder b, AuthorizationPredicate? p)
    {
        if (p is null)
        {
            b.Append('-');
            return;
        }

        b.Append((int)p.Kind).Append('(');
        Text(b, p.Name);
        Text(b, p.Value);
        Predicate(b, p.Left);
        b.Append(',');
        Predicate(b, p.Right);
        b.Append(')');
    }

    internal static void Filter(StringBuilder b, SemanticFilterExpression? filter)
    {
        switch (filter)
        {
            case null:
                b.Append('-');
                break;
            case SemanticFieldFilter f:
                b.Append("f(").Append(Number(f.Field.Value)).Append(',').Append((int)f.Operator);
                Value(b, f.Value);
                b.Append(')');
                break;
            case SemanticRelationshipFilter r:
                b.Append("r(").Append(Number(r.Relationship.Value)).Append(',').Append((int)r.Quantifier).Append(',');
                Filter(b, r.Predicate);
                b.Append(')');
                break;
            case SemanticAggregateFilter a:
                b.Append("g(").Append(Number(a.Relationship.Value)).Append(',').Append((int)a.Aggregate).Append(',')
                    .Append(a.Field is { } field ? Number(field.Value) : "-").Append(',').Append((int)a.Operator);
                Value(b, a.Value);
                Filter(b, a.Predicate);
                b.Append(')');
                break;
            case SemanticAndFilter and:
                b.Append("and(");
                foreach (var part in and.Expressions) Filter(b, part);
                b.Append(')');
                break;
            case SemanticOrFilter or:
                b.Append("or(");
                foreach (var part in or.Expressions) Filter(b, part);
                b.Append(')');
                break;
            default:
                throw new NotSupportedException($"Unknown filter '{filter.GetType().Name}'.");
        }
    }

    /// <summary>The canonical form of one value, shared with the access verifier.</summary>
    internal static string EncodeValue(object? value)
    {
        var b = new StringBuilder();
        Value(b, value);
        return b.ToString();
    }

    // Values use explicit cross-language encodings; unsupported runtime-specific types are refused.
    private static void Value(StringBuilder b, object? value)
    {
        switch (value)
        {
            case null:
                b.Append("|-");
                break;
            case bool x:
                b.Append(x ? "|b:1" : "|b:0");
                break;
            case int or long or short or byte:
                b.Append("|i:").Append(Number((IFormattable)value));
                break;
            case decimal d:
                b.Append("|d:").Append(d.ToString("0.############################", CultureInfo.InvariantCulture));
                break;
            case float f:
                // Encode IEEE-754 bits so Java and .NET produce identical canonical text.
                var singleBits = float.IsNaN(f)
                    ? 0x7fc00000U
                    : unchecked((uint)BitConverter.SingleToInt32Bits(f));
                b.Append("|f32:").Append(singleBits.ToString("x8", CultureInfo.InvariantCulture));
                break;
            case double d:
                // Bit representation preserves signed zero and avoids runtime-specific decimal formatting.
                var doubleBits = double.IsNaN(d)
                    ? 0x7ff8000000000000UL
                    : unchecked((ulong)BitConverter.DoubleToInt64Bits(d));
                b.Append("|f64:").Append(doubleBits.ToString("x16", CultureInfo.InvariantCulture));
                break;
            case string s:
                b.Append("|s");
                Text(b, s);
                break;
            case Guid g:
                b.Append("|u:").Append(g.ToString("D"));
                break;
            case IEnumerable list:
                b.Append("|[");
                foreach (var item in list) Value(b, item);
                b.Append(']');
                break;
            default:
                throw new NotSupportedException($"Cannot fingerprint a value of type '{value.GetType().Name}'.");
        }
    }
}
