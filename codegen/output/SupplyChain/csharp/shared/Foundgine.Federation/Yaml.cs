using System.Text;

namespace Foundgine.Federation;

/// <summary>
/// Dependency-free reader for the YAML subset used by the federation definitions: block mappings and sequences,
/// plain/single/double-quoted scalars, flow sequences and flow mappings, and comments. Scalars stay strings.
/// Anchors, tags, multi-document streams and block scalars are rejected. Mirrors the Java <c>Yaml</c> class.
/// </summary>
public static class Yaml
{
    private sealed class Line(int indent, string text, int number)
    {
        public int Indent = indent;
        public string Text = text;
        public readonly int Number = number;
    }

    /// <summary>Deepest block or flow nesting accepted. The reader recurses, so an unbounded file could overflow the stack.</summary>
    public const int MaxDepth = 64;

    [ThreadStatic] private static int blockDepth;

    public static object? Parse(string source)
    {
        blockDepth = 0;
        if (source.StartsWith('\uFEFF')) source = source[1..]; // a byte-order mark is not content
        var lines = new List<Line>();
        var raw = source.Replace("\r\n", "\n").Split('\n');
        for (var i = 0; i < raw.Length; i++)
        {
            var line = raw[i];
            if (line.TrimStart(' ').StartsWith('\t'))
                throw Error(i + 1, "tabs are not allowed for indentation");
            var text = StripComment(line);
            if (string.IsNullOrWhiteSpace(text)) continue;
            if (text.Trim() is "---" or "...") throw Error(i + 1, "multi-document streams are not supported");
            lines.Add(new Line(IndentOf(text), text.Trim(), i + 1));
        }
        if (lines.Count == 0) return new Dictionary<string, object?>();
        var cursor = 0;
        var value = Block(lines, ref cursor, lines[0].Indent);
        if (cursor != lines.Count) throw Error(lines[cursor].Number, "unexpected indentation");
        return value;
    }

    private static object Block(List<Line> lines, ref int cursor, int indent)
    {
        if (++blockDepth > MaxDepth) throw Error(lines[cursor].Number, $"nesting deeper than {MaxDepth} levels");
        try { return IsItem(lines[cursor].Text) ? Sequence(lines, ref cursor, indent) : Mapping(lines, ref cursor, indent); }
        finally { blockDepth--; }
    }

    private static List<object?> Sequence(List<Line> lines, ref int cursor, int indent)
    {
        var result = new List<object?>();
        while (cursor < lines.Count)
        {
            var line = lines[cursor];
            if (line.Indent < indent || (line.Indent == indent && !IsItem(line.Text))) break;
            if (line.Indent > indent) throw Error(line.Number, "bad sequence indentation");
            var item = line.Text == "-" ? "" : line.Text[2..].Trim();
            if (item.Length == 0)
            {
                cursor++;
                result.Add(cursor < lines.Count && lines[cursor].Indent > indent ? Block(lines, ref cursor, lines[cursor].Indent) : null);
            }
            else if (KeyEnd(item) > 0 && !item.StartsWith('[') && !item.StartsWith('{'))
            {
                line.Indent = indent + (line.Text.Length - line.Text[1..].TrimStart().Length);
                line.Text = item;
                result.Add(Mapping(lines, ref cursor, line.Indent));
            }
            else
            {
                result.Add(Scalar(item, line.Number));
                cursor++;
            }
        }
        return result;
    }

    private static Dictionary<string, object?> Mapping(List<Line> lines, ref int cursor, int indent)
    {
        var result = new Dictionary<string, object?>(StringComparer.Ordinal);
        while (cursor < lines.Count)
        {
            var line = lines[cursor];
            if (line.Indent < indent) break;
            if (line.Indent > indent || IsItem(line.Text)) throw Error(line.Number, "bad mapping indentation");
            var end = KeyEnd(line.Text);
            if (end <= 0) throw Error(line.Number, "expected 'key: value'");
            var key = Unquote(line.Text[..end].Trim(), line.Number);
            if (result.ContainsKey(key)) throw Error(line.Number, $"duplicate key '{key}'");
            var rest = line.Text[(end + 1)..].Trim();
            cursor++;
            if (rest.Length > 0) result[key] = Scalar(rest, line.Number);
            else if (cursor < lines.Count && lines[cursor].Indent > indent) result[key] = Block(lines, ref cursor, lines[cursor].Indent);
            else if (cursor < lines.Count && lines[cursor].Indent == indent && IsItem(lines[cursor].Text)) result[key] = Sequence(lines, ref cursor, indent);
            else result[key] = null;
        }
        return result;
    }

    private static object Scalar(string text, int number)
    {
        if (text.StartsWith('[') || text.StartsWith('{'))
        {
            var parser = new Flow(text, number);
            var value = parser.Value();
            parser.Ws();
            if (parser.I != text.Length) throw Error(number, "unexpected text after flow value");
            return value;
        }
        if (text[0] is '&' or '*' or '!' or '|' or '>')
            throw Error(number, "anchors, aliases, tags and block scalars are not supported");
        return Unquote(text, number);
    }

    private static string Unquote(string text, int number)
    {
        if (text.Length >= 2 && text[0] == '\'' && text[^1] == '\'') return text[1..^1].Replace("''", "'");
        if (text.Length >= 2 && text[0] == '"' && text[^1] == '"')
            return Unescape(text[1..^1], number);
        if (text[0] is '\'' or '"') throw Error(number, "unterminated quoted scalar");
        return text;
    }

    private static bool IsItem(string text) => text == "-" || text.StartsWith("- ", StringComparison.Ordinal);

    private static int KeyEnd(string text)
    {
        var quote = '\0';
        for (var i = 0; i < text.Length; i++)
        {
            var c = text[i];
            if (quote != '\0') { if (c == quote) quote = '\0'; continue; }
            if (c is '\'' or '"' && i == 0) { quote = c; continue; }
            if (c is '[' or '{') return -1;
            if (c == ':' && (i + 1 == text.Length || text[i + 1] == ' ')) return i;
        }
        return -1;
    }

    /// <summary>Decodes the body of a double-quoted scalar in one pass, so an escaped backslash can never be re-read as the start of another escape.</summary>
    private static string Unescape(string inner, int number)
    {
        var b = new StringBuilder();
        for (var i = 0; i < inner.Length; i++)
        {
            if (inner[i] != '\\') { b.Append(inner[i]); continue; }
            if (++i >= inner.Length) throw Error(number, "unterminated quoted scalar");
            b.Append(EscapeChar(inner[i], number));
        }
        return b.ToString();
    }

    private static char EscapeChar(char e, int number) => e switch
    {
        'n' => '\n',
        't' => '\t',
        'r' => '\r',
        '\\' => '\\',
        '"' => '"',
        _ => throw Error(number, $"unsupported escape '\\{e}'"),
    };

    /// <summary>Removes a trailing comment. A quote only opens a quoted scalar where a scalar can start, so the apostrophe in "Customer's" does not.</summary>
    private static string StripComment(string line)
    {
        var quote = '\0';
        for (var i = 0; i < line.Length; i++)
        {
            var c = line[i];
            if (quote != '\0')
            {
                if (quote == '"' && c == '\\') { i++; continue; }
                if (c == quote)
                {
                    if (quote == '\'' && i + 1 < line.Length && line[i + 1] == '\'') { i++; continue; }
                    quote = '\0';
                }
                continue;
            }
            if (c is '\'' or '"' && OpensQuote(line, i)) quote = c;
            else if (c == '#' && (i == 0 || line[i - 1] == ' ')) return line[..i].TrimEnd();
        }
        return line.TrimEnd();
    }

    private static bool OpensQuote(string line, int i)
    {
        var j = i - 1;
        while (j >= 0 && line[j] == ' ') j--;
        return j < 0 || line[j] is ':' or '-' or '[' or '{' or ',';
    }

    private static int IndentOf(string line) { var i = 0; while (i < line.Length && line[i] == ' ') i++; return i; }

    private static ArgumentException Error(int line, string message) => new($"YAML line {line}: {message}");

    private sealed class Flow(string s, int number)
    {
        public int I;
        private int depth;

        public void Ws() { while (I < s.Length && s[I] == ' ') I++; }

        public object Value()
        {
            if (++depth > MaxDepth) throw Error(number, $"nesting deeper than {MaxDepth} levels");
            try { return Value0(); } finally { depth--; }
        }

        private object Value0()
        {
            Ws();
            if (I >= s.Length) throw Error(number, "unexpected end of flow value");
            if (s[I] == '[')
            {
                I++; var list = new List<object?>(); Ws();
                if (Peek(']')) { I++; return list; }
                while (true) { list.Add(Value()); Ws(); if (Peek(',')) { I++; continue; } Expect(']'); return list; }
            }
            if (s[I] == '{')
            {
                I++; var map = new Dictionary<string, object?>(StringComparer.Ordinal); Ws();
                if (Peek('}')) { I++; return map; }
                while (true)
                {
                    Ws(); var key = Atom(true); Ws(); Expect(':');
                    if (!map.TryAdd(key, Value())) throw Error(number, $"duplicate key '{key}'");
                    Ws(); if (Peek(',')) { I++; continue; } Expect('}'); return map;
                }
            }
            return Atom(false);
        }

        private string Atom(bool key)
        {
            Ws();
            var c = s[I];
            if (c is '\'' or '"')
            {
                I++; var b = new StringBuilder();
                while (true)
                {
                    if (I >= s.Length) throw Error(number, "unterminated quoted scalar");
                    var d = s[I++];
                    if (d == c) { if (c == '\'' && I < s.Length && s[I] == '\'') { b.Append('\''); I++; continue; } break; }
                    if (c == '"' && d == '\\' && I < s.Length) { b.Append(EscapeChar(s[I++], number)); continue; }
                    b.Append(d);
                }
                return b.ToString();
            }
            var start = I;
            while (I < s.Length)
            {
                var d = s[I];
                if (d is ',' or ']' or '}' || (key && d == ':')) break;
                if (d == ':' && I + 1 < s.Length && s[I + 1] == ' ' && !key) break;
                I++;
            }
            var text = s[start..I].Trim();
            if (text.Length == 0) throw Error(number, "empty flow scalar");
            return text;
        }

        private bool Peek(char c) => I < s.Length && s[I] == c;

        private void Expect(char c) { Ws(); if (!Peek(c)) throw Error(number, $"expected '{c}'"); I++; }
    }
}
