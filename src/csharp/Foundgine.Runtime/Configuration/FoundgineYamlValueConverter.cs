using System;
using System.Collections;
using System.Globalization;
using System.Text.RegularExpressions;

namespace Foundgine.Runtime.Configuration;

/// <summary>Raised when a source value cannot be converted to its declared semantic type. Messages never echo the value.</summary>
public sealed class FoundgineYamlConversionException(string path, string type, string reason)
    : InvalidOperationException($"Cannot convert '{path}' to {type}: {reason}.")
{
    public string Path { get; } = path;
    public string Type { get; } = type;
}

/// <summary>
/// Converts source values (DB or API) to the YAML v1 semantic property types. Conversion is strict and
/// culture-invariant: lossy conversions (fractional to integer, out of range, NaN/Infinity) fail closed.
/// The Java converter implements the same table; both are covered by the same vectors.
/// </summary>
public static class FoundgineYamlValueConverter
{
    private static readonly Regex Zoned = new(@"(Z|[+-]\d{2}:\d{2})$", RegexOptions.Compiled | RegexOptions.CultureInvariant);

    public static object? Convert(object? value, string type, bool nullable, string path)
    {
        if (value is null)
            return nullable ? null : throw Fail(path, type, "null is not allowed");
        return type switch
        {
            "string" => value switch
            {
                string s => s,
                Guid g => g.ToString("D"),
                bool b => b ? "true" : "false",
                IFormattable f when IsNumber(value) => f.ToString(null, CultureInfo.InvariantCulture),
                _ => throw Fail(path, type, "unsupported source value")
            },
            "boolean" => value switch
            {
                bool b => b,
                string s when s.Equals("true", StringComparison.OrdinalIgnoreCase) => true,
                string s when s.Equals("false", StringComparison.OrdinalIgnoreCase) => false,
                _ => throw Fail(path, type, "expected true or false")
            },
            "int32" => checked32(ToInteger(value, path, type), path, type),
            "int64" => ToInteger(value, path, type),
            "decimal" => ToDecimal(value, path, type),
            "float32" => (float)Finite(ToDouble(value, path, type), path, type, float.MaxValue),
            "float64" => Finite(ToDouble(value, path, type), path, type, double.MaxValue),
            "uuid" => value switch
            {
                Guid g => g,
                string s when Guid.TryParseExact(s, "D", out var parsed) => parsed,
                _ => throw Fail(path, type, "expected a canonical UUID")
            },
            "date" => value switch
            {
                DateOnly d => d,
                string s when DateOnly.TryParseExact(s, "yyyy-MM-dd", CultureInfo.InvariantCulture, DateTimeStyles.None, out var d) => d,
                _ => throw Fail(path, type, "expected yyyy-MM-dd")
            },
            "time" => value switch
            {
                TimeOnly t => t,
                string s when TimeOnly.TryParseExact(s, ["HH:mm:ss", "HH:mm:ss.FFFFFFF"], CultureInfo.InvariantCulture, DateTimeStyles.None, out var t) => t,
                _ => throw Fail(path, type, "expected HH:mm:ss")
            },
            "datetime" => value switch
            {
                DateTimeOffset o => o.ToUniversalTime(),
                string s when Zoned.IsMatch(s) &&
                    DateTimeOffset.TryParse(s, CultureInfo.InvariantCulture, DateTimeStyles.None, out var o) => o.ToUniversalTime(),
                _ => throw Fail(path, type, "expected an RFC 3339 timestamp with an explicit offset")
            },
            "binary" => value switch
            {
                byte[] bytes => bytes,
                string s => FromBase64(s, path, type),
                _ => throw Fail(path, type, "expected bytes or base64")
            },
            "object" => value is IDictionary ? value : throw Fail(path, type, "expected an object"),
            "array" => value is IEnumerable and not string ? value : throw Fail(path, type, "expected an array"),
            _ => throw Fail(path, type, "unknown semantic type")
        };
    }

    private static int checked32(long value, string path, string type) =>
        value is >= int.MinValue and <= int.MaxValue ? (int)value : throw Fail(path, type, "value is out of range");

    private static long ToInteger(object value, string path, string type)
    {
        switch (value)
        {
            case sbyte or byte or short or ushort or int or uint or long: return System.Convert.ToInt64(value, CultureInfo.InvariantCulture);
            case ulong u when u <= long.MaxValue: return (long)u;
            case decimal d when decimal.Truncate(d) == d && d >= long.MinValue && d <= long.MaxValue: return (long)d;
            case double d when double.IsFinite(d) && Math.Truncate(d) == d && d >= -9.2e18 && d <= 9.2e18: return (long)d;
            case string s when long.TryParse(s, NumberStyles.AllowLeadingSign, CultureInfo.InvariantCulture, out var parsed): return parsed;
            default: throw Fail(path, type, "expected a whole number in range");
        }
    }

    private static decimal ToDecimal(object value, string path, string type)
    {
        try
        {
            return value switch
            {
                decimal d => d,
                sbyte or byte or short or ushort or int or uint or long or ulong => System.Convert.ToDecimal(value, CultureInfo.InvariantCulture),
                double d when double.IsFinite(d) => (decimal)d,
                float f when float.IsFinite(f) => (decimal)f,
                string s when decimal.TryParse(s, NumberStyles.Float, CultureInfo.InvariantCulture, out var parsed) => parsed,
                _ => throw Fail(path, type, "expected a finite number")
            };
        }
        catch (OverflowException) { throw Fail(path, type, "value is out of range"); }
    }

    private static double ToDouble(object value, string path, string type) => value switch
    {
        double d => d,
        float f => f,
        decimal d => (double)d,
        sbyte or byte or short or ushort or int or uint or long or ulong => System.Convert.ToDouble(value, CultureInfo.InvariantCulture),
        string s when double.TryParse(s, NumberStyles.Float, CultureInfo.InvariantCulture, out var parsed) => parsed,
        _ => throw Fail(path, type, "expected a finite number")
    };

    private static double Finite(double value, string path, string type, double max) =>
        double.IsFinite(value) && Math.Abs(value) <= max ? value : throw Fail(path, type, "value is not finite or out of range");

    private static byte[] FromBase64(string s, string path, string type)
    {
        try { return System.Convert.FromBase64String(s); }
        catch (FormatException) { throw Fail(path, type, "expected base64"); }
    }

    private static bool IsNumber(object value) => value is sbyte or byte or short or ushort or int or uint or long or ulong or float or double or decimal;
    private static FoundgineYamlConversionException Fail(string path, string type, string reason) => new(path, type, reason);
}
