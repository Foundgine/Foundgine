using System.Collections;
using System.Globalization;
using System.Text;
using System.Text.Json;

namespace Foundgine.Workflow;

/// <summary>
/// A JSON reader and canonical writer that match Json.java: objects are <c>Dictionary&lt;string, object?&gt;</c>, arrays
/// <c>List&lt;object?&gt;</c>, numbers <c>decimal</c> (so a number must fit 28 digits; the Java side has no such limit), plus
/// string, bool and null. <see cref="Canonical"/> writes sorted keys (ordinal) and plain decimals with no trailing zeros,
/// so equal values give equal text whichever language wrote it.
/// </summary>
public static class WorkflowJson
{
    public static object? Parse(string text)
    {
        try
        {
            using var doc = JsonDocument.Parse(text);
            return Convert(doc.RootElement);
        }
        catch (JsonException e)
        {
            throw new StitchingException("Invalid JSON: " + e.Message);
        }
    }

    private static object? Convert(JsonElement e)
    {
        switch (e.ValueKind)
        {
            case JsonValueKind.Object:
                var map = new Dictionary<string, object?>(StringComparer.Ordinal);
                foreach (var p in e.EnumerateObject()) map[p.Name] = Convert(p.Value);
                return map;
            case JsonValueKind.Array:
                var list = new List<object?>();
                foreach (var x in e.EnumerateArray()) list.Add(Convert(x));
                return list;
            case JsonValueKind.String:
                return e.GetString();
            case JsonValueKind.Number:
                if (decimal.TryParse(e.GetRawText(), NumberStyles.Float, CultureInfo.InvariantCulture, out var d)) return d;
                throw new StitchingException("Number " + e.GetRawText() + " does not fit a decimal.");
            case JsonValueKind.True:
                return true;
            case JsonValueKind.False:
                return false;
            default:
                return null;
        }
    }

    /// <summary>Plain decimal without trailing zeros: 7, 7.0 and 7.00 are all "7".</summary>
    public static string Number(object value)
    {
        var d = value switch
        {
            decimal m => m,
            double x => System.Convert.ToDecimal(x, CultureInfo.InvariantCulture),
            float f => System.Convert.ToDecimal(f, CultureInfo.InvariantCulture),
            _ => System.Convert.ToDecimal(value, CultureInfo.InvariantCulture)
        };
        var s = d.ToString(CultureInfo.InvariantCulture);
        if (s.Contains('.')) s = s.TrimEnd('0').TrimEnd('.');
        return s is "-0" or "" ? "0" : s;
    }

    /// <summary>Sorted keys, no whitespace; scalars as JSON.</summary>
    public static string Canonical(object? value)
    {
        var sb = new StringBuilder();
        Write(sb, value);
        return sb.ToString();
    }

    private static void Write(StringBuilder sb, object? v)
    {
        switch (v)
        {
            case null:
                sb.Append("null");
                break;
            case string s:
                Quote(sb, s);
                break;
            case bool b:
                sb.Append(b ? "true" : "false");
                break;
            case decimal or double or float or int or long or short or byte or sbyte or uint or ulong or ushort:
                sb.Append(Number(v));
                break;
            case JsonElement el:
                // Rows deserialized by System.Text.Json (e.g. a Temporal payload typed object) arrive as JsonElement.
                Write(sb, Convert(el));
                break;
            case IDictionary d:
            {
                var keys = new List<string>();
                foreach (DictionaryEntry e in d) keys.Add((string)e.Key);
                keys.Sort(StringComparer.Ordinal);
                WriteObject(sb, keys, k => d[k]);
                break;
            }
            case IReadOnlyDictionary<string, object?> r:
            {
                var keys = r.Keys.ToList();
                keys.Sort(StringComparer.Ordinal);
                WriteObject(sb, keys, k => r[k]);
                break;
            }
            case IEnumerable items:
            {
                sb.Append('[');
                var first = true;
                foreach (var x in items)
                {
                    if (!first) sb.Append(',');
                    first = false;
                    Write(sb, x);
                }
                sb.Append(']');
                break;
            }
            default:
                throw new StitchingException("Cannot write " + v.GetType().FullName + " as JSON.");
        }
    }

    private static void WriteObject(StringBuilder sb, List<string> keys, Func<string, object?> get)
    {
        sb.Append('{');
        for (var i = 0; i < keys.Count; i++)
        {
            if (i > 0) sb.Append(',');
            Quote(sb, keys[i]);
            sb.Append(':');
            Write(sb, get(keys[i]));
        }
        sb.Append('}');
    }

    private static void Quote(StringBuilder sb, string s)
    {
        sb.Append('"');
        foreach (var c in s)
        {
            switch (c)
            {
                case '"': sb.Append("\\\""); break;
                case '\\': sb.Append("\\\\"); break;
                case '\n': sb.Append("\\n"); break;
                case '\r': sb.Append("\\r"); break;
                case '\t': sb.Append("\\t"); break;
                default:
                    if (c < 0x20) sb.Append("\\u").Append(((int)c).ToString("x4", CultureInfo.InvariantCulture));
                    else sb.Append(c);
                    break;
            }
        }
        sb.Append('"');
    }
}
