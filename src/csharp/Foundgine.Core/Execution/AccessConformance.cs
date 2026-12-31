using System.Collections.ObjectModel;
using System.Security.Cryptography;
using System.Text;
using Foundgine.Core.Abstractions;
using Foundgine.Core.Semantic.Planning;
using Foundgine.Core.Semantic.Query;

namespace Foundgine.Core.Execution;

// Provider-neutral conformance: an inspector says what an artifact will do, the verifier compares that with the
// manifest, and only the host's gate can approve. Mirrored in AccessConformance.java; both run
// src/conformance/access-verifier-vectors.json.

/// <summary>Where one field of an entity is stored. <paramref name="Member"/> is its name in row rules.</summary>
public sealed record StorageColumn(FieldId Field, string Member, string Column);

/// <summary><paramref name="Key"/> is the unique column a provider may add as the last sort term of a page.</summary>
/// <remarks>
/// <paramref name="CursorOutputs"/> lets a page of this entity also return its sort values and key to build the page
/// cursor. A cursor is encoded, not encrypted, so set it only if the caller may learn those values, including
/// fields that are sortable but not selectable.
/// </remarks>
public sealed record StorageEntity(
    EntityId Entity, string Object, IReadOnlyList<StorageColumn> Columns, string? Key = null,
    bool CursorOutputs = false);

/// <summary>How a relationship is joined. An optional relationship keeps parents that have no child.</summary>
/// <remarks><paramref name="Target"/> is the child entity. Filters and ordering that read related rows need it.</remarks>
public sealed record StorageRelationship(
    RelationshipId Relationship, string ParentColumn, string ChildColumn, bool Optional, EntityId? Target = null);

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
                if (e.CursorOutputs) b.Append('c');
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
                if (r.Target is { } target) b.Append('t').Append(target.Value);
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

/// <summary>
/// A column of a node, a context path, or a value in the manifest's canonical encoding. "rows", "count", "min" and
/// "max" operands read related rows and carry the subquery that says which.
/// </summary>
public sealed record AccessOperand(string Kind, int Node, string Text, AccessSubquery? Subquery = null);

/// <summary>
/// The rows of <paramref name="Object"/> whose <paramref name="Column"/> equals <paramref name="Outer"/>, limited
/// by <paramref name="Predicate"/>. Columns of these rows have node -1 in a subquery, -2 in one nested in it, and so
/// on, so that the names an artifact gives them do not matter.
/// </summary>
public sealed record AccessSubquery(string Object, AccessOperand Outer, string Column, AccessPredicate? Predicate);

/// <summary>
/// "and", "or", "not", a comparison (eq, neq, in, gt, gte, lt, lte) with two operands, or "exists" with a "rows"
/// operand on the left.
/// </summary>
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

/// <summary>Sorting by a column, or by <paramref name="Aggregate"/> when the column is empty.</summary>
public sealed record AccessOrder(string Column, bool Descending, AccessOperand? Aggregate = null);

/// <summary>
/// A returned column. <paramref name="Cursor"/> marks a value returned only to build a page cursor; it may be an
/// <paramref name="Aggregate"/>, and then the column is empty.
/// </summary>
public sealed record AccessOutput(
    string Name, int Node, string Column, bool Cursor = false, AccessOperand? Aggregate = null);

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
        string manifest, string binding, string authorization, IReadOnlyDictionary<string, string> contextValues,
        bool contextLimit = false, bool contextOffset = false)
    {
        ContextValues = contextValues;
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

    // Context path to the canonical text of the value approved for it.
    internal IReadOnlyDictionary<string, string> ContextValues { get; }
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

    /// <summary>
    /// <paramref name="context"/> supplies the values the artifact binds from the context, such as the tenant. The
    /// approval covers those values only. The host must take them from a source it trusts.
    /// </summary>
    public ExecutionApproval Approve(string provider, ExecutionManifest manifest, object artifact,
        ExecutionContext? context = null)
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
        var values = CaptureContext(context, AccessVerifier.ContextPaths(manifest, r, description));
        return new ExecutionApproval(this, provider, r.Inspector.Dialect, digest, manifest.Fingerprint,
            r.Binding.Fingerprint, manifest.AuthorizationFingerprint, values,
            description.Limit?.Kind == "context", description.Offset?.Kind == "context");
    }

    /// <summary>
    /// Call immediately before dispatch, with the authority, artifact and context about to be used. A page size or
    /// offset bound from the context is refused unless the context holds the authorized integer, and every other
    /// value bound from it must be the approved one. Returns a read-only copy of the context that was checked: bind
    /// parameters from that copy, not from the context passed in.
    /// </summary>
    public ExecutionContext EnsureApproved(ExecutionApproval approval, ExecutionManifest manifest, object artifact,
        ExecutionContext? context = null)
    {
        ArgumentNullException.ThrowIfNull(manifest);
        EnsureCovers(approval, manifest.Fingerprint, manifest.AuthorizationFingerprint, artifact);
        var root = manifest.Nodes.Single(x => x.ParentId is null);
        // Copied before it is checked, so a later change to the caller's values cannot reach the dispatch.
        var snapshot = Snapshot(context);
        if (approval.ContextLimit) EnsurePage(snapshot, ExecutionContextKeys.PaginationLimit, root.Limit);
        if (approval.ContextOffset) EnsurePage(snapshot, ExecutionContextKeys.PaginationOffset, root.Offset);
        EnsureContext(approval, snapshot);
        return snapshot;
    }

    private static ExecutionContext Snapshot(ExecutionContext? context) =>
        new(new ReadOnlyDictionary<string, object?>(
            new Dictionary<string, object?>(context?.EffectiveValues ?? new Dictionary<string, object?>(),
                StringComparer.Ordinal)))
        { DeadlineUtc = context?.DeadlineUtc };

    private static IReadOnlyDictionary<string, string> CaptureContext(ExecutionContext? context,
        IEnumerable<string> paths)
    {
        var values = new Dictionary<string, string>(StringComparer.Ordinal);
        foreach (var path in paths)
        {
            object? value = null;
            context?.EffectiveValues.TryGetValue(path, out value);
            if (value is null)
                throw new AccessRejectedException("access.context.missing", $"No value for '{path}'.");
            values[path] = Scalar(value)
                ? AccessValue.Encode(value)
                : throw new AccessRejectedException("access.context.unsupported", $"'{path}' is not a scalar.");
        }

        return values;
    }

    private static void EnsureContext(ExecutionApproval approval, ExecutionContext context)
    {
        foreach (var (path, approved) in approval.ContextValues)
        {
            context.EffectiveValues.TryGetValue(path, out var value);
            if (value is null || !Scalar(value) || AccessValue.Encode(value) != approved)
                throw new AccessRejectedException("access.context.mismatch", $"The value of '{path}' differs.");
        }
    }

    // Only values that cannot change after they were compared.
    private static bool Scalar(object value) =>
        value is bool or int or long or short or byte or decimal or float or double or string or Guid;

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
        foreach (var output in d.Outputs) Measure(output.Aggregate, 0, ref budget);
        foreach (var scope in d.Scopes)
        {
            Measure(scope.Predicate, 0, ref budget);
            foreach (var order in scope.OrderedBy) Measure(order.Aggregate, 0, ref budget);
        }

        if (d.Operation != "read") throw Reject("access.operation", "Only reads can be approved.");
        if (Verified(AccessGuarantee.Functions) && d.Functions.Count > 0)
            throw Reject("access.function.refused", "No function is declared.");
        if (d.Scopes.Count != manifest.Nodes.Count || d.Scopes.Select(x => x.Node).Distinct().Count() != d.Scopes.Count)
            throw Reject("access.scope.mismatch", "Scopes do not match the authorized nodes.");

        var used = new HashSet<string>(StringComparer.Ordinal);
        var outputs = new HashSet<(int, string)>();
        var cursorColumns = new HashSet<(int, string)>();
        var cursorAggregates = new HashSet<(int, string)>();
        foreach (var node in manifest.Nodes)
        {
            // Refused rather than partly checked. Connections are not modelled yet.
            if (node.ViaConnection is not null)
                throw Reject("access.manifest.unsupported", "Connections are not supported.");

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

            var readable = node.Fields
                .Concat(node.Reads.Where(x => x.Path.Count == 0 && x.Field is not null).Select(x => x.Field!.Value))
                .Select(Column).ToHashSet(StringComparer.Ordinal);
            var sorts = VerifyOrder(node, scope, entity, readable, r.Binding);
            // Only a first or later page of the root builds a cursor, and only where the host allows its values out.
            if (entity.CursorOutputs && node.ParentId is null && node.Limit is > 0 && node.Offset is null)
                foreach (var sort in sorts)
                    if (sort.Aggregate is null) cursorColumns.Add((node.Id, sort.Column));
                    else cursorAggregates.Add((node.Id, Canonical(sort.Aggregate)));

            // Taken from the manifest, not from the artifact, so it also holds when conditions are delegated.
            foreach (var hop in node.Reads.SelectMany(x => x.Path))
                used.Add(Related(hop, r.Binding).Entity.Object);

            if (Verified(AccessGuarantee.Predicates) &&
                Canonical(Expected(node, entity, r.Binding)) != Canonical(scope.Predicate))
                throw Reject("access.predicate.mismatch", $"Node {node.Id} condition differs.");
        }

        var root = manifest.Nodes.Single(x => x.ParentId is null);
        VerifyPage(root.Limit, d.Limit, ExecutionContextKeys.PaginationLimit);
        VerifyPage(root.Offset, d.Offset, ExecutionContextKeys.PaginationOffset);

        if (!used.SetEquals(d.Objects))
            throw Reject("access.object.undeclared", "The artifact touches an object outside the manifest.");

        if (d.Outputs.Select(x => x.Name).Distinct(StringComparer.Ordinal).Count() != d.Outputs.Count ||
            d.Outputs.Any(x => x.Aggregate is null
                ? !outputs.Contains((x.Node, x.Column)) &&
                  !(x.Cursor && cursorColumns.Contains((x.Node, x.Column)))
                : !x.Cursor || x.Column.Length > 0 ||
                  !cursorAggregates.Contains((x.Node, Canonical(x.Aggregate)))))
            throw Reject("access.output.unauthorized", "An output is not an authorized field.");
        if (outputs.Any(x => d.Outputs.All(o => o.Aggregate is not null || (o.Node, o.Column) != x)))
            throw Reject("access.output.missing", "An authorized field is not returned.");
    }

    // Sorting and paging belong to the root. The only addition allowed is the bound key, last and ascending, on
    // a page without an offset.
    // Returns every sort the node may have, the key included.
    private static IReadOnlyList<AccessOrder> VerifyOrder(ManifestNode node, AccessScope scope, StorageEntity entity,
        IReadOnlySet<string> readable, StorageBinding binding)
    {
        if (node.Continuation ||
            node.Order.Any(x => x.IsAggregate ? x.EffectivePath.Count != 1 : !x.IsRootField) ||
            (node.ParentId is not null && (node.Order.Count > 0 || node.Limit is not null || node.Offset is not null)))
            throw Reject("access.manifest.unsupported", "This sorting or paging cannot be compared.");

        var expected = node.Order.Select(x => x.IsAggregate
            ? new AccessOrder("", x.Direction == SemanticSortDirection.Desc, Aggregate(node, entity, binding, x))
            : new AccessOrder(
                Single(entity.Columns.Where(c => c.Field == x.Field)).Column,
                x.Direction == SemanticSortDirection.Desc)).ToList();
        var tieBreaker = node.Limit is > 0 && node.Offset is null && entity.Key is { } key &&
                         expected.All(x => x.Column != key)
            ? new AccessOrder(key, false)
            : null;

        if (scope.OrderedBy.Any(x => x.Aggregate is null && !readable.Contains(x.Column) && x != tieBreaker))
            throw Reject("access.order.unauthorized", $"Node {node.Id} orders by another column.");
        var actual = scope.OrderedBy.Select(Canonical).ToArray();
        IReadOnlyList<AccessOrder> allowed = tieBreaker is null ? expected : [..expected, tieBreaker];
        if (actual.SequenceEqual(expected.Select(Canonical)) || actual.SequenceEqual(allowed.Select(Canonical)))
            return allowed;
        throw Reject("access.order.mismatch", $"Node {node.Id} is sorted differently.");
    }

    private static AccessOperand Aggregate(ManifestNode node, StorageEntity entity, StorageBinding binding,
        SemanticOrderTerm term)
    {
        var (relationship, target) = Related(term.EffectivePath[0], binding);
        var rule = RelatedRule(node, relationship.Relationship);
        var subquery = new AccessSubquery(target.Object,
            new AccessOperand("column", node.Id, relationship.ParentColumn), relationship.ChildColumn,
            rule is null ? null : Rule(rule, -1, target, 0));
        return term.Aggregate switch
        {
            SemanticOrderAggregate.Count => new("count", 0, "", subquery),
            SemanticOrderAggregate.Min or SemanticOrderAggregate.Max => new(
                term.Aggregate == SemanticOrderAggregate.Min ? "min" : "max", 0,
                Single(target.Columns.Where(c => c.Field == term.Field)).Column, subquery),
            _ => throw Unsupported()
        };
    }

    private static (StorageRelationship Relationship, StorageEntity Entity) Related(RelationshipId id,
        StorageBinding binding)
    {
        var relationship = Single(binding.Relationships.Where(x => x.Relationship == id));
        return relationship.Target is { } target
            ? (relationship, Single(binding.Entities.Where(x => x.Entity == target)))
            : throw Reject("access.binding.incomplete", "A relationship read by a condition has no target.");
    }

    private static AuthorizationPredicate? RelatedRule(ManifestNode node, RelationshipId relationship) =>
        Single(node.RelatedRules.Where(x => x.Relationship == relationship)).Predicate;

    // Every context value the artifact says it binds. A delegated provider may not report its conditions, so the
    // paths named by the authorized row rules are added for it.
    public static IReadOnlyCollection<string> ContextPaths(ExecutionManifest manifest, ProviderRegistration r,
        AccessDescription d)
    {
        var paths = new SortedSet<string>(StringComparer.Ordinal);
        foreach (var scope in d.Scopes)
        {
            Collect(scope.Predicate, paths);
            foreach (var order in scope.OrderedBy) Collect(order.Aggregate, paths);
        }

        foreach (var output in d.Outputs) Collect(output.Aggregate, paths);

        if (r.Capabilities[AccessGuarantee.Predicates] != CapabilityLevel.Verified)
            foreach (var node in manifest.Nodes)
            {
                Collect(node.RowRule, paths, 0);
                foreach (var related in node.RelatedRules) Collect(related.Predicate, paths, 0);
            }
        return paths;
    }

    private static void Collect(AccessPredicate? p, ISet<string> paths)
    {
        if (p is null) return;
        Collect(p.Left, paths);
        Collect(p.Right, paths);
        foreach (var child in p.Children) Collect(child, paths);
    }

    private static void Collect(AccessOperand? o, ISet<string> paths)
    {
        if (o?.Kind == "context") paths.Add(o.Text);
        Collect(o?.Subquery?.Predicate, paths);
    }

    private static void Collect(AuthorizationPredicate? p, ISet<string> paths, int depth)
    {
        if (p is null) return;
        if (depth > MaxDepth) throw Reject("access.limit", "The row rule is too deep.");
        if (p is
            {
                Kind: AuthorizationPredicateKind.MemberAccess,
                Left.Kind: AuthorizationPredicateKind.ContextParameter
            })
            paths.Add(p.Left.Name + "." + p.Name);
        Collect(p.Left, paths, depth + 1);
        Collect(p.Right, paths, depth + 1);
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

    private static AccessPredicate? Expected(ManifestNode node, StorageEntity entity, StorageBinding binding)
    {
        var parts = new List<AccessPredicate>();
        if (node.RowRule is not null) parts.Add(Rule(node.RowRule, node.Id, entity, 0));
        if (node.Filter is not null) parts.Add(Filter(node.Filter, node, node.Id, entity, binding, 0, 0));
        return And(parts);
    }

    private static AccessPredicate? And(List<AccessPredicate> parts) =>
        parts.Count switch { 0 => null, 1 => parts[0], _ => new AccessPredicate("and", parts) };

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

    // For mutations, which do not model related rows: a condition that reads them is refused.
    private static AccessPredicate Filter(SemanticFilterExpression f, int alias, StorageEntity entity, int depth) =>
        Filter(f, null, alias, entity, null, 0, depth);

    // alias is the node id, or -level inside a subquery.
    private static AccessPredicate Filter(SemanticFilterExpression f, ManifestNode? node, int alias,
        StorageEntity entity, StorageBinding? binding, int level, int depth)
    {
        if (depth > MaxDepth) throw Reject("access.limit", "The filter is too deep.");
        AccessPredicate Same(SemanticFilterExpression x) =>
            Filter(x, node, alias, entity, binding, level, depth + 1);

        // The rows behind one relationship, with its row rule and then the condition on them.
        AccessSubquery Rows(RelationshipId id, SemanticFilterExpression? predicate, bool negate,
            out StorageEntity target)
        {
            if (node is null || binding is null) throw Unsupported();
            var (relationship, related) = Related(id, binding);
            target = related;
            var parts = new List<AccessPredicate>();
            if (RelatedRule(node, id) is { } rule) parts.Add(Rule(rule, -(level + 1), related, 0));
            if (predicate is not null)
            {
                var inner = Filter(predicate, node, -(level + 1), related, binding, level + 1, depth + 1);
                parts.Add(negate ? new AccessPredicate("not", [inner]) : inner);
            }

            return new AccessSubquery(related.Object,
                new AccessOperand("column", alias, relationship.ParentColumn), relationship.ChildColumn, And(parts));
        }

        switch (f)
        {
            case SemanticAndFilter and:
                return new("and", and.Expressions.Select(Same).ToArray());
            case SemanticOrFilter or:
                return new("or", or.Expressions.Select(Same).ToArray());
            case SemanticFieldFilter x:
                return new(x.Operator.ToString().ToLowerInvariant(), [],
                    new("column", alias, Single(entity.Columns.Where(c => c.Field == x.Field)).Column),
                    new("value", 0, ExecutionManifest.EncodeValue(x.Value)));
            case SemanticRelationshipFilter x:
            {
                var all = x.Quantifier == SemanticRelationshipQuantifier.All;
                var exists = new AccessPredicate("exists", [],
                    new("rows", 0, "", Rows(x.Relationship, x.Predicate, all, out _)));
                return x.Quantifier switch
                {
                    SemanticRelationshipQuantifier.Some => exists,
                    SemanticRelationshipQuantifier.None or SemanticRelationshipQuantifier.All => new("not", [exists]),
                    _ => throw Unsupported()
                };
            }
            case SemanticAggregateFilter x:
            {
                var subquery = Rows(x.Relationship, x.Predicate, false, out var target);
                AccessOperand left;
                object? value = x.Value;
                if (x.Aggregate == SemanticFilterAggregate.Count)
                {
                    if (!AggregateExecutionStrategyResolver.TryGetIntegral(value, out var count)) throw Unsupported();
                    value = count;
                    left = new("count", 0, "", subquery);
                }
                else
                {
                    if (x.Field is not { } field) throw Unsupported();
                    left = new(x.Aggregate == SemanticFilterAggregate.Min ? "min" : "max", 0,
                        Single(target.Columns.Where(c => c.Field == field)).Column, subquery);
                }

                return new(x.Operator.ToString().ToLowerInvariant(), [], left,
                    new("value", 0, ExecutionManifest.EncodeValue(value)));
            }
            default:
                throw Unsupported();
        }
    }

    private static void Measure(AccessPredicate? p, int depth, ref int budget)
    {
        if (p is null) return;
        if (depth > MaxDepth || --budget < 0) throw Reject("access.limit", "A condition is too large.");
        foreach (var child in p.Children) Measure(child, depth + 1, ref budget);
        Measure(p.Left, depth, ref budget);
        Measure(p.Right, depth, ref budget);
    }

    private static void Measure(AccessOperand? o, int depth, ref int budget)
    {
        if (o?.Subquery is not { } q) return;
        if (depth > MaxDepth || --budget < 0) throw Reject("access.limit", "A condition is too large.");
        Measure(q.Outer, depth + 1, ref budget);
        Measure(q.Predicate, depth + 1, ref budget);
    }

    // Only reordering and flattening of AND and OR are treated as equal.
    private static string Canonical(AccessPredicate? p)
    {
        if (p is null) return "-";
        p = Existence(p);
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
            AccessText.Append(b, Canonical(p.Left));
            AccessText.Append(b, Canonical(p.Right));
        }

        return b.ToString();
    }

    private static string Canonical(AccessOperand? o)
    {
        if (o is null) return "-";
        var b = new StringBuilder();
        AccessText.Append(b, o.Kind);
        b.Append(o.Node).Append(';');
        AccessText.Append(b, o.Text);
        if (o.Subquery is { } q)
        {
            AccessText.Append(b, q.Object);
            AccessText.Append(b, Canonical(q.Outer));
            AccessText.Append(b, q.Column);
            AccessText.Append(b, Canonical(q.Predicate));
        }

        return b.ToString();
    }

    private static string Canonical(AccessOrder o)
    {
        var b = new StringBuilder();
        AccessText.Append(b, o.Column);
        b.Append(o.Descending ? '1' : '0');
        AccessText.Append(b, Canonical(o.Aggregate));
        return b.ToString();
    }

    // Some comparisons with a count only ask whether there is a row, and a provider may write them that way.
    private static AccessPredicate Existence(AccessPredicate p)
    {
        if (p is not { Left: { Kind: "count", Subquery: not null } left, Right: { Kind: "value" } right } ||
            p.Children.Count > 0)
            return p;
        bool? found = (p.Kind, right.Text) switch
        {
            ("gt", "|i:0") or ("gte", "|i:1") or ("neq", "|i:0") => true,
            ("eq", "|i:0") or ("lt", "|i:1") or ("lte", "|i:0") => false,
            _ => null
        };
        if (found is null) return p;
        var exists = new AccessPredicate("exists", [], left with { Kind = "rows" });
        return found.Value ? exists : new AccessPredicate("not", [exists]);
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
