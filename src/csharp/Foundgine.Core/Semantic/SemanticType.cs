namespace Foundgine.Core.Semantic;

/// <summary>
/// Provider-independent semantic type information. CLR types may still be
/// retained by adapters/providers, but semantic consumers should use this
/// contract rather than depending on System.Type.
/// </summary>
public abstract record SemanticType
{
    public sealed record Scalar(SemanticScalarKind Kind) : SemanticType;

    /// <summary>
    /// An enumeration and its member names. The members are part of the semantic contract (they are the values
    /// a filter or mutation may use), so they take part in the contract fingerprint. They are distinct and kept
    /// in ordinal order (the same canonical order the Java SDK uses), so the declaration order of the members does
    /// not change the fingerprint.
    /// </summary>
    public sealed record Enum : SemanticType
    {
        public Enum(string name, IEnumerable<string> members)
        {
            ArgumentNullException.ThrowIfNull(name);
            ArgumentNullException.ThrowIfNull(members);
            Name = name;
            Members = Array.AsReadOnly(members.Select(m => m ?? throw new ArgumentException("Enum members must not be null.", nameof(members)))
                .Distinct(StringComparer.Ordinal).Order(StringComparer.Ordinal).ToArray());
        }

        public string Name { get; }

        public IReadOnlyList<string> Members { get; }

        public bool Equals(Enum? other) =>
            other is not null && string.Equals(Name, other.Name, StringComparison.Ordinal) && Members.SequenceEqual(other.Members, StringComparer.Ordinal);

        public override int GetHashCode()
        {
            var hash = new HashCode();
            hash.Add(Name, StringComparer.Ordinal);
            foreach (var member in Members) hash.Add(member, StringComparer.Ordinal);
            return hash.ToHashCode();
        }
    }

    public sealed record Object(string Name) : SemanticType;

    public sealed record Collection(SemanticType ElementType) : SemanticType;

    public static SemanticType FromClrType(Type type)
    {
        ArgumentNullException.ThrowIfNull(type);

        var nullable = Nullable.GetUnderlyingType(type);
        if (nullable is not null)
            return FromClrType(nullable);

        if (type == typeof(byte[])) return new Scalar(SemanticScalarKind.Bytes);
        if (type.IsArray)
            return new Collection(FromClrType(type.GetElementType()!));

        if (type.IsEnum)
            return new Enum(type.Name, type.GetEnumNames());

        if (type == typeof(string) || type == typeof(char)) return new Scalar(SemanticScalarKind.String);
        if (type == typeof(bool)) return new Scalar(SemanticScalarKind.Boolean);
        if (type == typeof(byte) || type == typeof(sbyte) || type == typeof(short) || type == typeof(ushort) ||
            type == typeof(int)) return new Scalar(SemanticScalarKind.Int32);
        if (type == typeof(uint) || type == typeof(long) || type == typeof(ulong))
            return new Scalar(SemanticScalarKind.Int64);
        if (type == typeof(float) || type == typeof(double) || type == typeof(decimal))
            return new Scalar(SemanticScalarKind.Decimal);
        if (type == typeof(DateTime) || type == typeof(DateTimeOffset)) return new Scalar(SemanticScalarKind.DateTime);
        if (type == typeof(Guid)) return new Scalar(SemanticScalarKind.Guid);

        var enumerable = type.GetInterfaces()
            .Append(type)
            .FirstOrDefault(x => x.IsGenericType && x.GetGenericTypeDefinition() == typeof(IEnumerable<>));
        if (enumerable is not null)
            return new Collection(FromClrType(enumerable.GetGenericArguments()[0]));

        return new Object(type.Name);
    }
}

public enum SemanticScalarKind : byte
{
    String,
    Int32,
    Int64,
    Decimal,
    Boolean,
    DateTime,
    Guid,
    Bytes
}
