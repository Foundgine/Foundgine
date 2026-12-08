using System.Globalization;
using System.Text;

namespace Foundgine.Stitching;

/// <summary>An object whose keys keep the order they were added in.</summary>
internal sealed class JsonObject : List<KeyValuePair<string, object?>>
{
    public void Add(string key, object? value) => Add(new KeyValuePair<string, object?>(key, value));
}

internal sealed class JsonArray : List<object?>
{
}

/// <summary>
/// The one JSON layout both language implementations write: two-space indent, every element on its own line, LF line ends,
/// only <c>"</c>, <c>\</c> and control characters escaped. Hand-written so the output is byte-identical across languages and
/// needs no serializer (no reflection, nothing for the trimmer or the native compiler to preserve).
/// </summary>
internal static class JsonText
{
    public static void Write(StringBuilder text, object? value, int depth)
    {
        switch (value)
        {
            case string s:
                Quote(text, s);
                break;
            case int i:
                text.Append(i.ToString(CultureInfo.InvariantCulture));
                break;
            case bool b:
                text.Append(b ? "true" : "false");
                break;
            case JsonObject o:
                if (o.Count == 0) { text.Append("{}"); break; }
                text.Append("{\n");
                for (var i = 0; i < o.Count; i++)
                {
                    Indent(text, depth + 1);
                    Quote(text, o[i].Key);
                    text.Append(": ");
                    Write(text, o[i].Value, depth + 1);
                    text.Append(i < o.Count - 1 ? ",\n" : "\n");
                }

                Indent(text, depth);
                text.Append('}');
                break;
            case JsonArray a:
                if (a.Count == 0) { text.Append("[]"); break; }
                text.Append("[\n");
                for (var i = 0; i < a.Count; i++)
                {
                    Indent(text, depth + 1);
                    Write(text, a[i], depth + 1);
                    text.Append(i < a.Count - 1 ? ",\n" : "\n");
                }

                Indent(text, depth);
                text.Append(']');
                break;
            default:
                throw new InvalidOperationException($"Cannot write {value?.GetType().Name ?? "null"} as JSON.");
        }
    }

    private static void Indent(StringBuilder text, int depth) => text.Append(' ', depth * 2);

    private static void Quote(StringBuilder text, string value)
    {
        text.Append('"');
        foreach (var c in value)
        {
            switch (c)
            {
                case '"': text.Append("\\\""); break;
                case '\\': text.Append("\\\\"); break;
                case '\n': text.Append("\\n"); break;
                case '\r': text.Append("\\r"); break;
                case '\t': text.Append("\\t"); break;
                case '\b': text.Append("\\b"); break;
                case '\f': text.Append("\\f"); break;
                default:
                    if (c < 0x20) text.Append("\\u").Append(((int)c).ToString("x4", CultureInfo.InvariantCulture));
                    else text.Append(c);
                    break;
            }
        }

        text.Append('"');
    }
}
