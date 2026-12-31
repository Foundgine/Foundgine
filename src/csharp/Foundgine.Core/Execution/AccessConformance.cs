using System.Security.Cryptography;
using System.Text;
using Foundgine.Core.Abstractions;
using Foundgine.Core.Semantic.Query;

namespace Foundgine.Core.Execution;

// Provider-neutral conformance: an inspector says what an artifact will do, the verifier compares that with the
// manifest, and only the host's gate can approve. Mirrored in AccessConformance.java; both run
// src/conformance/access-verifier-vectors.json.

/// <summary>Where one field of an entity is stored. <paramref name="Member"/> is its name in row rules.</summary>
public sealed record StorageColumn(FieldId Field, string Member, string Column);

/// <summary><paramref name="Key"/> is the unique column a provider may add as the last sort term of a page.</summary>
public sealed record StorageEntity(
    EntityId Entity, string Object, IReadOnlyList<StorageColumn> Columns, string? Key = null);

/// <summary>How a relationship is joined. An optional relationship keeps parents that have no child.</summary>
public sealed record StorageRelationship(
    RelationshipId Relationship, string ParentColumn, string ChildColumn, bool Optional);

/// <summary>Host configuration: which physical objects each entity and relationship may use.</summary>
public sealed record StorageBinding(
    IReadOnlyList<StorageEntity> Entities, IReadOnlyList<StorageRelationship> Relationships)
{
    public string Fingerprint
    {
        get
        {
            var b = new StringBuilder("foundgine-storage-binding-v1");
            foreach (var e in Entities.OrderBy(x => x.Entity.Value))
            {
                AccessText.Append(b.Append('|').Append(e.Entity.Value), e.Object);
                if (e.Key is not null) AccessText.Append(b.Append('k'), e.Key);
                foreach (var c in e.Columns.OrderBy(x => x.Field.Value))
                {
                    AccessText.Append(b.Append(',').Append(c.Field.Value), c.Member);
                    AccessText.Append(b, c.Column);
                }
            }

            foreach (var r in Relationships.OrderBy(x => x.Relationship.Value))
            {
                AccessText.Append(b.Append('|').Append(r.Relationship.Value), r.ParentColumn);
                AccessText.Append(b, r.ChildColumn);
                b.Append(r.Optional ? '1' : '0');
            }

            return AccessText.Digest(b.ToString());
        }
    }
}

/// <summary>The canonical text of one value, for inspectors to use in "value" operands.</summary>
public static class AccessValue
{
    public static string Encode(object? value) => ExecutionManifest.EncodeValue(value);
}

public enum AccessJoin { Root, Inner, LeftOuter }

/// <summary>A column of a node, a context path, or a value in the manifest's canonical encoding.</summary>
public sealed record AccessOperand(string Kind, int Node, string Text);

/// <summary>"and", "or", "not", or a comparison (eq, neq, in, gt, gte, lt, lte) with two operands.</summary>
public sealed record AccessPredicate(
    string Kind,
    IReadOnlyList<AccessPredicate> Children,
    AccessOperand? Left = null,
    AccessOperand? Right = null);

/// <summary>One object the artifact reads, with the condition that limits its rows.</summary>
public sealed record AccessScope(
    int Node,
    int? Parent,
    string Object,
    AccessJoin Join,
    string? ParentColumn,
    string? ChildColumn,
    AccessPredicate? Predicate,
    IReadOnlyList<AccessOrder> OrderedBy);

public sealed record AccessOrder(string Column, bool Descending);

public sealed record AccessOutput(string Name, int Node, string Column);

/// <summary>What an artifact will actually do, in neutral terms.</summary>
public sealed record AccessDescription(
    string Operation,
    IReadOnlyList<string> Objects,
    IReadOnlyList<string> Functions,
    IReadOnlyList<AccessScope> Scopes,
    IReadOnlyList<AccessOutput> Outputs,
    AccessOperand? Limit = null,
    AccessOperand? Offset = null);

/// <summary>A description, or a reason code saying why the artifact cannot be proven.</summary>
public sealed record ArtifactInspection(AccessDescription? Description, string? Reason)
{
    public static ArtifactInspection Unprovable(string reason) => new(null, reason);
}

public sealed record ArtifactDigest(string Artifact, string Parameters);

/// <summary>Supplied by a provider package and registered by the host. Must not be the compiler.</summary>
public interface IArtifactInspector
{
    string Dialect { get; }
    ArtifactDigest Digest(object artifact);
    ArtifactInspection Inspect(object artifact);
}

public enum AccessGuarantee { Objects, Projection, Predicates, Joins, Functions }

public enum CapabilityLevel { Unsupported, Verified, Delegated }

/// <summary>The host's registration of one provider.</summary>
public sealed record ProviderRegistration(
    string Provider,
    IArtifactInspector Inspector,
    IReadOnlyDictionary<AccessGuarantee, CapabilityLevel> Capabilities,
    StorageBinding Binding,
    IReadOnlySet<AccessGuarantee>? AcceptedDelegations = null);

public sealed class AccessRejectedException(string code, string detail)
    : InvalidOperationException(code + ": " + detail)
{
    public string Code { get; } = code;
}

/// <summary>Proof that a host gate verified one exact artifact. Only the gate can create one.</summary>
public sealed class ExecutionApproval
{
    internal ExecutionApproval(AccessGate issuer, string provider, string dialect, ArtifactDigest digest,
        string manifest, string binding, string authorization, bool contextLimit = false,
        bool contextOffset = false)
    {
        ContextLimit = contextLimit;
        ContextOffset = contextOffset;
        Issuer = issuer;
        Provider = provider;
        Dialect = dialect;
        ArtifactDigest = digest.Artifact;
        ParametersDigest = digest.Parameters;
        ManifestFingerprint = manifest;
        BindingFingerprint = binding;
        AuthorizationFingerprint = authorization;
    }

    internal AccessGate Issuer { get; }
    internal bool ContextLimit { get; }
    internal bool ContextOffset { get; }
    public string Provider { get; }
    public string Dialect { get; }
    public string ArtifactDigest { get; }
    public string ParametersDigest { get; }
    public string ManifestFingerprint { get; }
    public string BindingFingerprint { get; }
    public string AuthorizationFingerprint { get; }
    public string VerifierVersion => AccessVerifier.Version;
}

/// <summary>Built by the host. A dispatcher asks the same gate whether an approval still covers its artifact.</summary>
public sealed partial class AccessGate
{
    private readonly Dictionary<string, ProviderRegistration> _providers = new(StringComparer.Ordinal);

    public AccessGate(IEnumerable<ProviderRegistration> registrations)
    {
        foreach (var r in registrations)
        {
            if (r.Inspector is IProviderPlanCompiler)
                throw new InvalidOperationException(
                    $"Provider '{r.Provider}' registers a compiler as its inspector; it would approve itself.");
            // Copied, so later changes to the caller's collections do not change the policy.
            var copy = r with
            {
                Capabilities = new Dictionary<AccessGuarantee, CapabilityLevel>(r.Capabilities),
                AcceptedDelegations = new HashSet<AccessGuarantee>(r.AcceptedDelegations ?? new HashSet<AccessGuarantee>())
            };
            if (!_providers.TryAdd(r.Provider, copy))
                throw new InvalidOperationException($"Provider '{r.Provider}' is registered twice.");
        }
    }

    public ExecutionApproval Approve(string provider, ExecutionManifest manifest, object artifact)
    {
        ArgumentNullException.ThrowIfNull(manifest);
        ArgumentNullException.ThrowIfNull(artifact);
        var r = Registration(provider);
        ArtifactDigest digest;
        ArtifactInspection inspection;
        try
        {
            digest = r.Inspector.Digest(artifact);
            inspection = r.Inspector.Inspect(artifact);
            if (r.Inspector.Digest(artifact) != digest)
                throw new AccessRejectedException("access.artifact.changed", "The artifact changed while inspected.");
        }
        catch (Exception e) when (e is not AccessRejectedException)
        {
            throw new AccessRejectedException("access.unprovable", "The inspector failed.");
        }

        if (inspection.Description is not { } description)
            throw new AccessRejectedException("access.unprovable", inspection.Reason ?? "no-reason");

        AccessVerifier.Verify(manifest, r, description);
        return new ExecutionApproval(this, provider, r.Inspector.Dialect, digest, manifest.Fingerprint,
            r.Binding.Fingerprint, manifest.AuthorizationFingerprint,
            description.Limit?.Kind == "context", description.Offset?.Kind == "context");
    }

    /// <summary>
    /// Call immediately before dispatch, with the authority, artifact and context about to be used. A page size or
    /// offset bound from the context is refused unless the context holds the authorized integer.
    /// </summary>
    public void EnsureApproved(ExecutionApproval approval, ExecutionManifest manifest, object artifact,
        ExecutionContext? context = null)
    {
        ArgumentNullException.ThrowIfNull(manifest);
        EnsureCovers(approval, manifest.Fingerprint, manifest.AuthorizationFingerprint, artifact);
        var root = manifest.Nodes.Single(x => x.ParentId is null);
        if (approval.ContextLimit) EnsurePage(context, ExecutionContextKeys.PaginationLimit, root.Limit);
        if (approval.ContextOffset) EnsurePage(context, ExecutionContextKeys.PaginationOffset, root.Offset);
    }

    // Only integers: a provider would round or parse anything else into a value nobody compared.
    private static void EnsurePage(ExecutionContext? context, string key, int? authorized)
    {
        object? value = null;
        context?.EffectiveValues.TryGetValue(key, out value);
        long? actual = value switch { int i => i, long l => l, short s => s, byte b => b, _ => null };
        if (actual is null || actual != authorized)
            throw new AccessRejectedException("access.page.mismatch", "The bound limit or offset differs.");
    }

    private void EnsureCovers(ExecutionApproval approval, string manifest, string authorization, object artifact)
    {
        ArgumentNullException.ThrowIfNull(approval);
        if (!ReferenceEquals(approval.Issuer, this))
            throw new AccessRejectedException("access.approval.foreign", "Another gate issued this approval.");
        var r = Registration(approval.Provider);
        ArtifactDigest digest;
        try
        {
            digest = r.Inspector.Digest(artifact);
        }
        catch (Exception e) when (e is not AccessRejectedException)
        {
            throw new AccessRejectedException("access.approval.mismatch", "The artifact can no longer be read.");
        }

        if (digest.Artifact != approval.ArtifactDigest || digest.Parameters != approval.ParametersDigest ||
            manifest != approval.ManifestFingerprint || authorization != approval.AuthorizationFingerprint ||
            r.Binding.Fingerprint != approval.BindingFingerprint || r.Inspector.Dialect != approval.Dialect)
            throw new AccessRejectedException("access.approval.mismatch", "The approval does not cover this dispatch.");
    }

    private ProviderRegistration Registration(string provider) =>
        _providers.TryGetValue(provider, out var r)
            ? r
            : throw new AccessRejectedException("access.inspector.missing", $"No inspector for '{provider}'.");
}

/// <summary>Compares what is allowed with what the artifact will do. Anything unproven is refused.</summary>
internal static partial class AccessVerifier
{
    public const string Version = "foundgine-access-verifier-v1";
    private const int MaxNodes = 64, MaxItems = 512, MaxDepth = 32, MaxPredicates = 1000;

    public static void Verify(ExecutionManifest manifest, ProviderRegistration r, AccessDescription d)
    {
        CheckCapabilities(r);

        bool Verified(AccessGuarantee g) => r.Capabilities[g] == CapabilityLevel.Verified;

        if (manifest.Nodes.Count > MaxNodes || d.Scopes.Count > MaxNodes || d.Objects.Count > MaxItems ||
            d.Outputs.Count > MaxItems || d.Functions.Count > MaxItems ||
            d.Scopes.Any(x => x.OrderedBy.Count > MaxItems))
            throw Reject("access.limit", "Too many nodes, objects or columns.");
        var budget = MaxPredicates;
        foreach (var scope in d.Scopes) Measure(scope.Predicate, 0, ref budget);

        if (d.Operation != "read") throw Reject("access.operation", "Only reads can be approved.");
        if (Verified(AccessGuarantee.Functions) && d.Functions.Count > 0)
            throw Reject("access.function.refused", "No function is declared.");
        if (d.Scopes.Count != manifest.Nodes.Count || d.Scopes.Select(x => x.Node).Distinct().Count() != d.Scopes.Count)
            throw Reject("access.scope.mismatch", "Scopes do not match the authorized nodes.");

        var used = new HashSet<string>(StringComparer.Ordinal);
        var outputs = new HashSet<(int, string)>();
        foreach (var node in manifest.Nodes)
        {
            // Refused rather than partly checked. Related-row reads and connections are not modelled yet.
            if (node.ViaConnection is not null || node.Reads.Any(x => x.Path.Count > 0))
                throw Reject("access.manifest.unsupported", "Related-row reads and connections are not supported.");

            var scope = d.Scopes.FirstOrDefault(x => x.Node == node.Id)
                        ?? throw Reject("access.scope.mismatch", $"Node {node.Id} has no scope.");
            var entity = Single(r.Binding.Entities.Where(x => x.Entity == node.EntityId));
            if (scope.Parent != node.ParentId) throw Reject("access.scope.mismatch", $"Node {node.Id} parent.");
            if (scope.Object != entity.Object)
                throw Reject("access.object.undeclared", $"Node {node.Id} reads '{scope.Object}'.");
            used.Add(entity.Object);

            if (Verified(AccessGuarantee.Joins)) VerifyJoin(node, scope, r.Binding);

            string Column(FieldId field) => Single(entity.Columns.Where(x => x.Field == field)).Column;
            foreach (var field in node.Fields) outputs.Add((node.Id, Column(field)));

            var readable = node.Fields.Concat(node.Reads.Where(x => x.Field is not null).Select(x => x.Field!.Value))
                .Select(Column).ToHashSet(StringComparer.Ordinal);
            VerifyOrder(node, scope, entity, readable);

            if (Verified(AccessGuarantee.Predicates) &&
                Canonical(Expected(node, entity)) != Canonical(scope.Predicate))
                throw Reject("access.predicate.mismatch", $"Node {node.Id} condition differs.");
        }

        var root = manifest.Nodes.Single(x => x.ParentId is null);
        VerifyPage(root.Limit, d.Limit, ExecutionContextKeys.PaginationLimit);
        VerifyPage(root.Offset, d.Offset, ExecutionContextKeys.PaginationOffset);

        if (!used.SetEquals(d.Objects))
            throw Reject("access.object.undeclared", "The artifact touches an object outside the manifest.");

        if (d.Outputs.Select(x => x.Name).Distinct(StringComparer.Ordinal).Count() != d.Outputs.Count ||
            d.Outputs.Any(x => !outputs.Contains((x.Node, x.Column))))
            throw Reject("access.output.unauthorized", "An output is not an authorized field.");
        if (outputs.Any(x => d.Outputs.All(o => (o.Node, o.Column) != x)))
            throw Reject("access.output.missing", "An authorized field is not returned.");
    }

    // Sorting and paging belong to the root. The only addition allowed is the bound key, last and ascending, on
    // a page without an offset.
    private static void VerifyOrder(ManifestNode node, AccessScope scope, StorageEntity entity,
        IReadOnlySet<string> readable)
    {
        if (node.Continuation || node.Order.Any(x => !x.IsRootField || x.IsAggregate) ||
            (node.ParentId is not null && (node.Order.Count > 0 || node.Limit is not null || node.Offset is not null)))
            throw Reject("access.manifest.unsupported", "This sorting or paging cannot be compared.");

        var expected = node.Order.Select(x => new AccessOrder(
            Single(entity.Columns.Where(c => c.Field == x.Field)).Column,
            x.Direction == SemanticSortDirection.Desc)).ToList();
        var tieBreaker = node.Limit is > 0 && node.Offset is null && entity.Key is { } key &&
                         expected.All(x => x.Column != key)
            ? new AccessOrder(key, false)
            : null;

        if (scope.OrderedBy.Any(x => !readable.Contains(x.Column) && x != tieBreaker))
            throw Reject("access.order.unauthorized", $"Node {node.Id} orders by another column.");
        if (scope.OrderedBy.SequenceEqual(expected)) return;
        if (tieBreaker is not null && scope.OrderedBy.SequenceEqual(expected.Append(tieBreaker))) return;
        throw Reject("access.order.mismatch", $"Node {node.Id} is sorted differently.");
    }

    // A value bound from the pagination context is compared by EnsureApproved.
    private static void VerifyPage(int? authorized, AccessOperand? actual, string contextKey)
    {
        var matches = authorized is null
            ? actual is null
            : actual is not null &&
              ((actual.Kind == "context" && actual.Text == contextKey) ||
               (actual.Kind == "value" && actual.Text == ExecutionManifest.EncodeValue(authorized)));
        if (!matches) throw Reject("access.page.mismatch", "The limit or offset differs.");
    }

    private static void CheckCapabilities(ProviderRegistration r)
    {
        foreach (var g in Enum.GetValues<AccessGuarantee>())
        {
            var level = r.Capabilities.GetValueOrDefault(g);
            if (level == CapabilityLevel.Verified) continue;
            // Only what happens inside a remote system can be delegated; what is touched and returned cannot.
            if (level != CapabilityLevel.Delegated ||
                g is AccessGuarantee.Objects or AccessGuarantee.Projection)
                throw Reject("access.capability.unsupported", g.ToString());
            if (r.AcceptedDelegations?.Contains(g) != true)
                throw Reject("access.capability.delegated", g.ToString());
        }
    }

    private static void VerifyJoin(ManifestNode node, AccessScope scope, StorageBinding binding)
    {
        var relationship = node.ViaRelationship is { } id
            ? Single(binding.Relationships.Where(x => x.Relationship == id))
            : null;
        if ((relationship is null) != (node.ParentId is null))
            throw Reject("access.join.mismatch", $"Node {node.Id} has no relationship.");
        var join = relationship is null ? AccessJoin.Root
            : relationship.Optional ? AccessJoin.LeftOuter : AccessJoin.Inner;
        if (scope.Join != join || scope.ParentColumn != relationship?.ParentColumn ||
            scope.ChildColumn != relationship?.ChildColumn)
            throw Reject("access.join.mismatch", $"Node {node.Id} is joined differently.");
    }

    private static AccessPredicate? Expected(ManifestNode node, StorageEntity entity)
    {
        var parts = new List<AccessPredicate>();
        if (node.RowRule is not null) parts.Add(Rule(node.RowRule, node.Id, entity, 0));
        if (node.Filter is not null) parts.Add(Filter(node.Filter, node.Id, entity, 0));
        return parts.Count switch { 0 => null, 1 => parts[0], _ => new AccessPredicate("and", parts) };
    }

    private static AccessPredicate Rule(AuthorizationPredicate p, int node, StorageEntity entity, int depth)
    {
        if (depth > MaxDepth) throw Reject("access.limit", "The row rule is too deep.");
        AccessPredicate Inner(AuthorizationPredicate? x) => Rule(x ?? throw Unsupported(), node, entity, depth + 1);
        return p.Kind switch
        {
            AuthorizationPredicateKind.And => new("and", [Inner(p.Left), Inner(p.Right)]),
            AuthorizationPredicateKind.Or => new("or", [Inner(p.Left), Inner(p.Right)]),
            AuthorizationPredicateKind.Not => new("not", [Inner(p.Left)]),
            AuthorizationPredicateKind.Equal => new("eq", [], Operand(p.Left, node, entity), Operand(p.Right, node, entity)),
            AuthorizationPredicateKind.NotEqual => new("neq", [], Operand(p.Left, node, entity), Operand(p.Right, node, entity)),
            _ => throw Unsupported()
        };
    }

    private static AccessOperand Operand(AuthorizationPredicate? p, int node, StorageEntity entity) => p switch
    {
        { Kind: AuthorizationPredicateKind.Constant } => new("value", 0, ExecutionManifest.EncodeValue(p.Value)),
        { Kind: AuthorizationPredicateKind.MemberAccess, Left.Kind: AuthorizationPredicateKind.ContextParameter } =>
            new("context", 0, p.Left.Name + "." + p.Name),
        {
            Kind: AuthorizationPredicateKind.MemberAccess,
            Left.Kind: AuthorizationPredicateKind.ResourceParameter or AuthorizationPredicateKind.Parameter
        } => new("column", node, Single(entity.Columns.Where(x => x.Member == p.Name)).Column),
        _ => throw Unsupported()
    };

    private static AccessPredicate Filter(SemanticFilterExpression f, int node, StorageEntity entity, int depth)
    {
        if (depth > MaxDepth) throw Reject("access.limit", "The filter is too deep.");
        return f switch
        {
            SemanticAndFilter and => new("and", and.Expressions.Select(x => Filter(x, node, entity, depth + 1)).ToArray()),
            SemanticOrFilter or => new("or", or.Expressions.Select(x => Filter(x, node, entity, depth + 1)).ToArray()),
            SemanticFieldFilter x => new(x.Operator.ToString().ToLowerInvariant(), [],
                new("column", node, Single(entity.Columns.Where(c => c.Field == x.Field)).Column),
                new("value", 0, ExecutionManifest.EncodeValue(x.Value))),
            _ => throw Unsupported()
        };
    }

    private static void Measure(AccessPredicate? p, int depth, ref int budget)
    {
        if (p is null) return;
        if (depth > MaxDepth || --budget < 0) throw Reject("access.limit", "A condition is too large.");
        foreach (var child in p.Children) Measure(child, depth + 1, ref budget);
    }

    // Only reordering and flattening of AND and OR are treated as equal.
    private static string Canonical(AccessPredicate? p)
    {
        if (p is null) return "-";
        var b = new StringBuilder();
        AccessText.Append(b, p.Kind);
        if (p.Kind is "and" or "or")
        {
            if (p.Left is not null || p.Right is not null || p.Children.Count == 0) throw Unsupported();
            var parts = new List<string>();
            Flatten(p, p.Kind, parts);
            parts.Sort(StringComparer.Ordinal);
            foreach (var part in parts) AccessText.Append(b, part);
        }
        else
        {
            foreach (var child in p.Children) AccessText.Append(b, Canonical(child));
            foreach (var o in new[] { p.Left, p.Right })
            {
                if (o is null) { b.Append('-'); continue; }
                AccessText.Append(b, o.Kind);
                b.Append(o.Node).Append(';');
                AccessText.Append(b, o.Text);
            }
        }

        return b.ToString();
    }

    private static void Flatten(AccessPredicate p, string kind, List<string> parts)
    {
        foreach (var child in p.Children)
            if (child.Kind == kind && child.Children.Count > 0) Flatten(child, kind, parts);
            else parts.Add(Canonical(child));
    }

    private static T Single<T>(IEnumerable<T> matches) where T : class
    {
        var found = matches.Take(2).ToArray();
        return found.Length == 1
            ? found[0]
            : throw Reject("access.binding.incomplete", "The storage binding is missing or ambiguous.");
    }

    private static AccessRejectedException Unsupported() =>
        Reject("access.manifest.unsupported", "A condition cannot be compared.");

    private static AccessRejectedException Reject(string code, string detail) => new(code, detail);
}

internal static class AccessText
{
    // Length-prefixed, so adjacent values cannot run into each other.
    public static void Append(StringBuilder b, string value) => b.Append(value.Length).Append(':').Append(value);

    public static string Digest(string text) =>
        Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(text))).ToLowerInvariant();
}
