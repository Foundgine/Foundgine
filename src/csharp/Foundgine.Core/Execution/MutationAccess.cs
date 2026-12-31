using System.Globalization;
using System.Text;
using Foundgine.Core.Abstractions;
using Foundgine.Core.Execution.Mutation;
using Foundgine.Core.Semantic.Planning;
using Foundgine.Core.Semantic.Planning.Mutation;

namespace Foundgine.Core.Execution;

// The write half of the neutral contract. Mirrored in MutationConformance.java; both run
// src/conformance/access-write-vectors.json.

/// <summary>The authority of one write batch, derived only from the authorized mutation IR.</summary>
public sealed class MutationManifest
{
    private MutationManifest(ExecutionMutationIR ir, SemanticPlanAuthorizationBinding binding)
    {
        Operations = ir.Operations.ToArray();
        ContractFingerprint = binding.ContractFingerprint;
        AuthorizationFingerprint = binding.AuthorizationFingerprint;
        Fingerprint = ComputeFingerprint(
            ir.RequiredSecurityInvariants.Distinct(StringComparer.Ordinal).Order(StringComparer.Ordinal));
    }

    internal IReadOnlyList<MutationOperation> Operations { get; }
    public string ContractFingerprint { get; }
    public string AuthorizationFingerprint { get; }
    public string Fingerprint { get; }

    /// <summary>Refuses an operation that the authorizer did not write row rules for.</summary>
    public static MutationManifest From(ExecutionMutationIR ir, SemanticPlanAuthorizationBinding binding)
    {
        ArgumentNullException.ThrowIfNull(ir);
        ArgumentNullException.ThrowIfNull(binding);
        if (ir.Operations.Count == 0 || ir.Operations.Any(x => x.RowRules is null))
            throw new InvalidOperationException("Every operation of an authorized write carries its row rules.");
        // Values that flow between operations are read from the field sources, so the edges must agree with them.
        ir.ValidateDerivedDependencies();
        return new MutationManifest(ir, binding);
    }

    internal static FieldId FieldOf(MutationEntitySchema entity, ColumnId column)
    {
        var fields = entity.Fields.Where(x => x.Value == column).Take(2).ToArray();
        return fields.Length == 1
            ? fields[0].Key
            : throw new InvalidOperationException($"A column of '{entity.Name}' has no single field.");
    }

    // Canonical text, mirrored in MutationConformance.java.
    private string ComputeFingerprint(IEnumerable<string> invariants)
    {
        var b = new StringBuilder("foundgine-mutation-manifest-v1");
        ExecutionManifest.Text(b, ContractFingerprint);
        ExecutionManifest.Text(b, AuthorizationFingerprint);
        foreach (var invariant in invariants) ExecutionManifest.Text(b, invariant);
        foreach (var op in Operations)
        {
            b.Append("|op:").Append(op.Kind.ToString().ToLowerInvariant()).Append(',').Append(Number(op.Entity.Id.Value));
            b.Append("|set:");
            foreach (var (field, value) in op.Fields.Select(x => (Field: FieldOf(op.Entity, x.Column), Value: x))
                         .OrderBy(x => x.Field.Value))
            {
                b.Append(Number(field.Value)).Append('=');
                if (value.Source is { } source)
                    b.Append("@").Append(source.SourceOperationIndex).Append('.').Append(Number(source.SourceField.Value));
                else b.Append(ExecutionManifest.EncodeValue(value.Value));
                b.Append(',');
            }

            b.Append("|conflict:");
            foreach (var column in (op.ConflictColumns ?? []).Select(x => FieldOf(op.Entity, x)).OrderBy(x => x.Value))
                b.Append(Number(column.Value)).Append(',');
            b.Append("|return:");
            foreach (var field in (op.ReturnFields ?? []).OrderBy(x => x.Value))
                b.Append(Number(field.Value)).Append(',');
            b.Append("|filter:");
            ExecutionManifest.Filter(b, op.Filter);
            b.Append("|target:");
            ExecutionManifest.Predicate(b, op.RowRules!.Target);
            b.Append("|values:");
            ExecutionManifest.Predicate(b, op.RowRules.Values);
            b.Append("|related:");
            foreach (var related in op.RowRules.Related.OrderBy(x => x.Relationship.Value))
            {
                b.Append(Number(related.Relationship.Value)).Append('=');
                ExecutionManifest.Predicate(b, related.Predicate);
                b.Append(',');
            }
        }

        return AccessText.Digest(b.ToString());
    }

    private static string Number(IFormattable value) => value.ToString(null, CultureInfo.InvariantCulture);
}

public sealed record WriteAssignment(string Column, AccessOperand Value);

/// <summary>
/// One statement, request or in-memory step, with what it sets, limits, checks and returns. OnConflict is what an
/// upsert sets when the row already exists, and is empty for every other write.
/// </summary>
public sealed record WriteStep(
    string Kind,
    string Object,
    IReadOnlyList<WriteAssignment> Assignments,
    IReadOnlyList<WriteAssignment> OnConflict,
    AccessPredicate? Condition,
    AccessPredicate? NewValueRule,
    IReadOnlyList<string> ConflictColumns,
    IReadOnlyList<string> Returning);

public sealed record WriteDescription(
    bool Atomic,
    IReadOnlyList<string> Objects,
    IReadOnlyList<string> Functions,
    IReadOnlyList<WriteStep> Steps);

public sealed record WriteInspection(WriteDescription? Description, string? Reason);

public interface IWriteArtifactInspector : IArtifactInspector
{
    WriteInspection InspectWrite(object artifact);
}

public sealed partial class AccessGate
{
    /// <summary>Approves one exact artifact for an authorized write.</summary>
    public ExecutionApproval ApproveWrite(string provider, MutationManifest manifest, object artifact,
        ExecutionContext? context = null)
    {
        ArgumentNullException.ThrowIfNull(manifest);
        ArgumentNullException.ThrowIfNull(artifact);
        var r = Registration(provider);
        if (r.Inspector is not IWriteArtifactInspector inspector)
            throw new AccessRejectedException("access.inspector.missing", $"No write inspector for '{provider}'.");
        ArtifactDigest digest;
        WriteInspection inspection;
        try
        {
            digest = inspector.Digest(artifact);
            inspection = inspector.InspectWrite(artifact);
            if (inspector.Digest(artifact) != digest)
                throw new AccessRejectedException("access.artifact.changed", "The artifact changed while inspected.");
        }
        catch (Exception e) when (e is not AccessRejectedException)
        {
            throw new AccessRejectedException("access.unprovable", "The inspector failed.");
        }

        if (inspection.Description is not { } description)
            throw new AccessRejectedException("access.unprovable", inspection.Reason ?? "no-reason");

        AccessVerifier.VerifyWrite(manifest, r, description);
        var values = CaptureContext(context, AccessVerifier.ContextPaths(manifest, r, description));
        return new ExecutionApproval(this, provider, inspector.Dialect, digest, manifest.Fingerprint,
            r.Binding.Fingerprint, manifest.AuthorizationFingerprint, values);
    }

    /// <summary>Returns the checked, read-only copy of the context to bind parameters from.</summary>
    public ExecutionContext EnsureApproved(ExecutionApproval approval, MutationManifest manifest, object artifact,
        ExecutionContext? context = null)
    {
        ArgumentNullException.ThrowIfNull(manifest);
        EnsureCovers(approval, manifest.Fingerprint, manifest.AuthorizationFingerprint, artifact);
        var snapshot = Snapshot(context);
        EnsureContext(approval, snapshot);
        return snapshot;
    }
}

internal static partial class AccessVerifier
{
    public static IReadOnlyCollection<string> ContextPaths(MutationManifest manifest, ProviderRegistration r,
        WriteDescription d)
    {
        var paths = new SortedSet<string>(StringComparer.Ordinal);
        foreach (var step in d.Steps)
        {
            Collect(step.Condition, paths);
            Collect(step.NewValueRule, paths);
            foreach (var assignment in step.Assignments.Concat(step.OnConflict)) Collect(assignment.Value, paths);
        }

        if (r.Capabilities[AccessGuarantee.Predicates] != CapabilityLevel.Verified)
            foreach (var rules in manifest.Operations.Select(x => x.RowRules!))
            {
                Collect(rules.Target, paths, 0);
                Collect(rules.Values, paths, 0);
            }

        return paths;
    }

    public static void VerifyWrite(MutationManifest manifest, ProviderRegistration r, WriteDescription d)
    {
        CheckCapabilities(r);
        var predicates = r.Capabilities[AccessGuarantee.Predicates] == CapabilityLevel.Verified;

        if (manifest.Operations.Count > MaxNodes || d.Steps.Count > MaxNodes || d.Objects.Count > MaxItems ||
            d.Functions.Count > MaxItems || d.Steps.Any(x => x.Assignments.Count > MaxItems ||
                                                            x.OnConflict.Count > MaxItems ||
                                                            x.Returning.Count > MaxItems ||
                                                            x.ConflictColumns.Count > MaxItems))
            throw Reject("access.limit", "Too many steps, objects or columns.");
        var budget = MaxPredicates;
        foreach (var step in d.Steps)
        {
            Measure(step.Condition, 0, ref budget);
            Measure(step.NewValueRule, 0, ref budget);
        }

        if (r.Capabilities[AccessGuarantee.Functions] == CapabilityLevel.Verified && d.Functions.Count > 0)
            throw Reject("access.function.refused", "No function is declared.");
        if (d.Steps.Count != manifest.Operations.Count)
            throw Reject("access.scope.mismatch", "Steps do not match the authorized operations.");
        if (manifest.Operations.Count > 1 && !d.Atomic)
            throw Reject("access.atomicity", "A batch must be applied as one unit.");

        var entities = manifest.Operations
            .Select(op => Single(r.Binding.Entities.Where(x => x.Entity == op.Entity.Id))).ToArray();
        string Column(int i, FieldId field) => Single(entities[i].Columns.Where(x => x.Field == field)).Column;

        for (var i = 0; i < manifest.Operations.Count; i++)
        {
            var op = manifest.Operations[i];
            var step = d.Steps[i];
            var rules = op.RowRules!;
            if (rules.Related.Any(x => x.Predicate is not null))
                throw Reject("access.manifest.unsupported", "Related-row rules are not supported.");
            if (op.Kind == MutationKind.Create && op.Filter is not null ||
                op.Kind == MutationKind.Delete && op.Fields.Count > 0 ||
                op.Kind is MutationKind.Update or MutationKind.Delete && op.Filter is null ||
                op.Kind == MutationKind.Upsert && op.ConflictColumns is not { Count: > 0 })
                throw Reject("access.manifest.unsupported", "The operation is not well formed.");

            if (step.Kind != op.Kind.ToString().ToLowerInvariant())
                throw Reject("access.operation", $"Step {i} is another kind of write.");
            if (step.Object != entities[i].Object)
                throw Reject("access.object.undeclared", $"Step {i} writes '{step.Object}'.");

            var expected = new Dictionary<string, AccessOperand>(StringComparer.Ordinal);
            foreach (var field in op.Fields)
            {
                var column = Column(i, MutationManifest.FieldOf(op.Entity, field.Column));
                AccessOperand operand;
                if (field.Source is { } source)
                {
                    if (source.SourceOperationIndex < 0 || source.SourceOperationIndex >= i)
                        throw Reject("access.manifest.unsupported", "A value refers to a later operation.");
                    operand = new("result", source.SourceOperationIndex,
                        Column(source.SourceOperationIndex, source.SourceField));
                }
                else operand = new("value", 0, ExecutionManifest.EncodeValue(field.Value));

                if (!expected.TryAdd(column, operand))
                    throw Reject("access.manifest.unsupported", "A column is assigned twice.");
            }

            if (!SameAssignments(expected, step.Assignments))
                throw Reject("access.assignment.mismatch", $"Step {i} sets other values.");

            var conflicts = (op.ConflictColumns ?? []).Select(x => Column(i, MutationManifest.FieldOf(op.Entity, x)))
                .ToArray();
            var updated = op.Kind == MutationKind.Upsert
                ? expected.Where(x => !conflicts.Contains(x.Key)).ToDictionary(StringComparer.Ordinal)
                : new Dictionary<string, AccessOperand>(StringComparer.Ordinal);
            if (!SameAssignments(updated, step.OnConflict))
                throw Reject("access.assignment.mismatch", $"Step {i} changes an existing row differently.");
            if (!SameColumns(conflicts, step.ConflictColumns))
                throw Reject("access.conflict.mismatch", $"Step {i} identifies rows differently.");
            if (!SameColumns((op.ReturnFields ?? []).Select(x => Column(i, x)), step.Returning))
                throw Reject("access.output.unauthorized", $"Step {i} returns other columns.");

            if (!predicates) continue;
            var parts = new List<AccessPredicate>();
            if (rules.Target is not null && op.Kind != MutationKind.Create)
                parts.Add(Rule(rules.Target, i, entities[i], 0));
            if (op.Filter is not null) parts.Add(Filter(op.Filter, i, entities[i], 0));
            var condition = parts.Count switch { 0 => null, 1 => parts[0], _ => new AccessPredicate("and", parts) };
            if (Canonical(condition) != Canonical(step.Condition))
                throw Reject("access.predicate.mismatch", $"Step {i} condition differs.");
            var rule = rules.Values is null ? null : Rule(rules.Values, i, entities[i], 0);
            if (Canonical(rule) != Canonical(step.NewValueRule))
                throw Reject("access.predicate.mismatch", $"Step {i} new-value rule differs.");
        }

        if (!entities.Select(x => x.Object).ToHashSet(StringComparer.Ordinal).SetEquals(d.Objects))
            throw Reject("access.object.undeclared", "The artifact touches an object outside the manifest.");
    }

    private static bool SameAssignments(
        IReadOnlyDictionary<string, AccessOperand> expected, IReadOnlyList<WriteAssignment> actual) =>
        actual.Count == expected.Count &&
        actual.Select(x => x.Column).Distinct(StringComparer.Ordinal).Count() == expected.Count &&
        actual.All(x => expected.TryGetValue(x.Column, out var value) && value == x.Value);

    private static bool SameColumns(IEnumerable<string> expected, IReadOnlyList<string> actual)
    {
        var set = expected.ToHashSet(StringComparer.Ordinal);
        return actual.Count == set.Count && set.SetEquals(actual);
    }
}
