using System;
using System.Collections;
using System.Collections.Generic;
using System.Linq;
using Microsoft.CodeAnalysis;
using Microsoft.CodeAnalysis.Text;

// Lets C# records and init-only properties compile against netstandard2.0.
namespace System.Runtime.CompilerServices
{
    internal static class IsExternalInit { }
}

namespace Foundgine.Providers.Aot.Generator
{
    // The authorization generator's pipeline model. Everything here is plain data with value equality and holds no
    // syntax nodes, symbols or compilations, so Roslyn can compare it with the previous run and skip emission
    // when nothing that affects the generated source has changed.

    /// <summary>An array with element-wise equality, so records that contain lists compare by value.</summary>
    internal readonly struct EquatableArray<T> : IEquatable<EquatableArray<T>>, IEnumerable<T>
    {
        private readonly T[]? _items;

        public EquatableArray(IEnumerable<T> items) => _items = items.ToArray();

        public int Count => _items?.Length ?? 0;

        public bool Equals(EquatableArray<T> other)
        {
            var left = _items ?? System.Array.Empty<T>();
            var right = other._items ?? System.Array.Empty<T>();
            if (left.Length != right.Length) return false;
            var comparer = EqualityComparer<T>.Default;
            for (var i = 0; i < left.Length; i++)
                if (!comparer.Equals(left[i], right[i])) return false;
            return true;
        }

        public override bool Equals(object? obj) => obj is EquatableArray<T> other && Equals(other);

        public override int GetHashCode()
        {
            var comparer = EqualityComparer<T>.Default;
            var hash = 17;
            foreach (var item in _items ?? System.Array.Empty<T>())
                hash = unchecked(hash * 31 + (item is null ? 0 : comparer.GetHashCode(item)));
            return hash;
        }

        public IEnumerator<T> GetEnumerator() => ((IEnumerable<T>)(_items ?? System.Array.Empty<T>())).GetEnumerator();
        IEnumerator IEnumerable.GetEnumerator() => GetEnumerator();
    }

    internal static class EquatableArrayExtensions
    {
        public static EquatableArray<T> ToEquatableArray<T>(this IEnumerable<T> items) => new(items);
    }

    // Member names match the runtime IR enums, so emission is just ToString().
    internal enum Op { Read, Create, Update, Delete }
    internal enum GrantScope { None, Root, Nested }
    internal enum ScalarType { String, Int32, Int64, Uuid }
    internal enum FieldMode { IncludeAll, ExcludeAll }

    /// <summary>A source location kept as plain values, so a diagnostic can be compared and re-created without a syntax tree.</summary>
    internal sealed record LocationInfo(string FilePath, TextSpan TextSpan, LinePositionSpan LineSpan)
    {
        public Location ToLocation() => Location.Create(FilePath, TextSpan, LineSpan);

        public static LocationInfo? From(Location location) => location.SourceTree is null
            ? null
            : new LocationInfo(location.SourceTree.FilePath, location.SourceSpan, location.GetLineSpan().Span);
    }

    internal sealed record DiagnosticModel(string ModelName, string Message, LocationInfo? Location);

    /// <summary>One side of an actor-member == resource-member comparison.</summary>
    internal sealed record PredicateRef(bool IsActor, string Name);
    internal sealed record EqualPredicate(PredicateRef Left, PredicateRef Right);

    internal sealed record ClaimModel(string Member, string ClaimName, ScalarType Scalar);
    internal sealed record EntityModel(string SemanticId, string SourceType);
    internal sealed record MemberGrantModel(string Member, EquatableArray<Op> Operations);
    internal sealed record EvidenceModel(string ClaimName, string? Value, string? Pattern = null, int? MinLength = null, int? MaxLength = null);
    internal sealed record SelectionModel(FieldMode Mode, EquatableArray<string> Except);

    internal sealed record ConditionModel(
        string Capability,
        EqualPredicate? Predicate,
        long? MaxAgeSeconds,
        string? AuthTimeClaim,
        EquatableArray<EvidenceModel> Evidence);

    internal sealed record GrantModel(
        string EntityId,
        EquatableArray<Op> Operations,
        GrantScope Scope,
        EqualPredicate? Predicate,
        EquatableArray<MemberGrantModel> Fields,
        EquatableArray<MemberGrantModel> Relationships,
        EquatableArray<string> Capabilities,
        SelectionModel? Selection,
        EquatableArray<ConditionModel>? Conditions);

    internal sealed record RoleModel(string Name, EquatableArray<GrantModel> Grants);

    internal sealed record DeclarationModel(
        int SchemaVersion,
        string ActorType,
        EquatableArray<ClaimModel> Claims,
        EquatableArray<EntityModel> Entities,
        EquatableArray<RoleModel> Roles);

    internal sealed record EntityTypeModel(string Entity, string ClrType);

    /// <summary>The complete input of source emission for one model: either a declaration to emit or an error to report.</summary>
    internal sealed record GeneratedModel(
        string? Namespace,
        string ModelName,
        string GeneratedName,
        DeclarationModel? Declaration,
        EquatableArray<EntityTypeModel>? EntityTypes,
        DiagnosticModel? Error,
        string Narrowing = "",
        EquatableArray<string> ConfiguredClaims = default);
}

namespace Foundgine.Providers.Aot.Generator
{
    /// <summary>A diagnostic kept as plain values (descriptor, source location, message arguments) so a result can be compared.</summary>
    internal sealed record ReportedDiagnostic(DiagnosticDescriptor Descriptor, LocationInfo? Location, EquatableArray<string> Args)
    {
        public Diagnostic ToDiagnostic() => Diagnostic.Create(
            Descriptor,
            Location?.ToLocation() ?? Microsoft.CodeAnalysis.Location.None,
            Args.Cast<object>().ToArray());
    }

    /// <summary>Collects diagnostics during emission so they can travel inside a value-equatable result.</summary>
    internal sealed class DiagnosticSink
    {
        private readonly List<ReportedDiagnostic> _diagnostics = new();

        public IReadOnlyList<ReportedDiagnostic> Diagnostics => _diagnostics;

        public void Report(DiagnosticDescriptor descriptor, Location location, params string[] args) =>
            _diagnostics.Add(new ReportedDiagnostic(descriptor, LocationInfo.From(location), args.ToEquatableArray()));
    }

    /// <summary>Everything the output step needs from one metadata run: the generated source and its diagnostics.</summary>
    internal sealed record MetadataResult(string? Source, EquatableArray<ReportedDiagnostic> Diagnostics);
}
