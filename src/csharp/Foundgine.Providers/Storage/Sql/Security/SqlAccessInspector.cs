using System.Globalization;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using Foundgine.Core.Execution;
using Foundgine.Core.Semantic.Metadata;
using Foundgine.Providers.Storage.Sql.Query;

namespace Foundgine.Providers.Storage.Sql.Security;

public enum SqlAccessDialect { Postgres, Sqlite }

/// <summary>
/// Says what a <see cref="SqlPlan"/>'s command text will do. It reads only a closed subset of what the Foundgine
/// SQL compiler writes and shares no code with that compiler. The only subqueries read are the correlated EXISTS,
/// COUNT(*), MIN and MAX forms of filters, ordering and the cursor columns of a page. Anything else is unprovable: comments, literals, other
/// functions and subqueries, unquoted identifiers and cursor continuation included. A limit or offset is read as
/// one on root rows, so where a join can multiply them it must be written inside the root's own subquery. The EXISTS
/// guards there must each repeat an inner join, and then add nothing to what is read.
/// </summary>
public sealed class SqlAccessInspector(IMetadataProvider metadata, SqlAccessDialect dialect) : IArtifactInspector
{
    private const int MaxLength = 65536, MaxDepth = 32, MaxAliases = 64;

    public string Dialect => dialect == SqlAccessDialect.Postgres ? "postgresql" : "sqlite";

    private IMetadataProvider Metadata => metadata;

    public ArtifactDigest Digest(object artifact)
    {
        var plan = artifact as SqlPlan ?? throw new ArgumentException("Not a SQL plan.", nameof(artifact));
        var structure = new StringBuilder();
        var parameters = new StringBuilder();
        Add(structure, plan.CommandText);
        foreach (var c in plan.Columns)
        {
            Add(structure, c.ResultName);
            Add(structure, c.ColumnName);
            structure.Append(c.NodeId).Append(',').Append(c.EntityId.Value).Append(',').Append(c.FieldId.Value)
                .Append(c.IsCursor ? '1' : '0').Append(';');
        }

        Add(structure, plan.Pagination?.After ?? "");
        // What goes into the cursor is part of what was approved.
        if (plan.Pagination is { } page)
        {
            structure.Append(page.First).Append(';');
            foreach (var c in page.CursorValues)
            {
                Add(structure, c.ResultName);
                Add(structure, c.ClrType.FullName ?? "");
                structure.Append((int)c.Direction).Append(';');
            }
        }

        foreach (var p in plan.EffectiveParameters)
        {
            Add(parameters, p.Name);
            Add(parameters, p.ContextPath ?? "");
            Add(parameters, AccessValue.Encode(p.Value));
        }

        return new ArtifactDigest(Hash(structure), Hash(parameters));

        static void Add(StringBuilder b, string s) => b.Append(s.Length).Append(':').Append(s);
        static string Hash(StringBuilder b) =>
            Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(b.ToString()))).ToLowerInvariant();
    }

    public ArtifactInspection Inspect(object artifact)
    {
        if (artifact is not SqlPlan plan) return ArtifactInspection.Unprovable("sql.artifact");
        if (plan.CommandText.Length > MaxLength) return ArtifactInspection.Unprovable("sql.limit");
        if (plan.Pagination?.After is not null) return ArtifactInspection.Unprovable("sql.cursor");
        try
        {
            return new ArtifactInspection(new Parser(this, plan).Read(), null);
        }
        catch (Refused e)
        {
            return ArtifactInspection.Unprovable(e.Message);
        }
    }

    private sealed class Refused(string reason) : Exception(reason);

    private enum Kind { Name, Word, Parameter, Symbol, End }

    private readonly record struct Token(Kind Kind, string Text);

    private static List<Token> Tokenize(string sql)
    {
        var tokens = new List<Token>();
        var i = 0;
        while (i < sql.Length)
        {
            var c = sql[i];
            if (c == ' ')
            {
                i++;
            }
            else if (c == '"')
            {
                var name = new StringBuilder();
                for (i++; ; i++)
                {
                    if (i >= sql.Length || sql[i] == '\0') throw new Refused("sql.syntax");
                    if (sql[i] != '"') name.Append(sql[i]);
                    else if (i + 1 < sql.Length && sql[i + 1] == '"') name.Append(sql[++i]);
                    else break;
                }

                if (name.Length == 0) throw new Refused("sql.syntax");
                tokens.Add(new(Kind.Name, name.ToString()));
                i++;
            }
            else if (c == '@')
            {
                var start = ++i;
                while (i < sql.Length && (char.IsAsciiLetterOrDigit(sql[i]) || sql[i] == '_')) i++;
                if (i == start) throw new Refused("sql.syntax");
                tokens.Add(new(Kind.Parameter, sql[start..i]));
            }
            else if (c is >= 'A' and <= 'Z')
            {
                var start = i;
                while (i < sql.Length && sql[i] is >= 'A' and <= 'Z') i++;
                tokens.Add(new(Kind.Word, sql[start..i]));
            }
            else
            {
                var two = i + 1 < sql.Length ? sql.Substring(i, 2) : "";
                var symbol = two is "<>" or ">=" or "<=" ? two
                    : sql.AsSpan(i).StartsWith("9223372036854775807") ? "9223372036854775807"
                    : c is '(' or ')' or ',' or '.' or '=' or '<' or '>' or '*' or '1' ? c.ToString()
                    : throw new Refused("sql.syntax");
                tokens.Add(new(Kind.Symbol, symbol));
                i += symbol.Length;
            }
        }

        tokens.Add(new(Kind.End, ""));
        return tokens;
    }

    // A condition with the aliases it reads, so that it can be given to the right scope.
    private sealed record Condition(AccessPredicate Predicate, IReadOnlySet<int> Aliases, List<Condition>? Parts);

    private sealed record Selected(int Alias, string Column, string Name, AccessOperand? Aggregate);

    private sealed class Table
    {
        public required string Object;
        public required int Node;
        public int? Parent;
        public AccessJoin Join = AccessJoin.Root;
        public string? ParentColumn, ChildColumn;
        public readonly List<AccessPredicate> Conditions = [];
        public readonly List<AccessOrder> OrderedBy = [];
    }

    private sealed class Parser(SqlAccessInspector owner, SqlPlan plan)
    {
        private readonly List<Token> _tokens = Tokenize(plan.CommandText);
        private readonly Dictionary<string, SqlParameterBinding> _parameters = Bindings(plan);
        private readonly HashSet<string> _used = new(StringComparer.Ordinal);
        private readonly List<Table> _tables = [];
        private readonly List<string> _scopes = []; // Aliases of the subqueries being read, outermost first.
        private readonly HashSet<string> _related = new(StringComparer.Ordinal);
        private int _at;
        private bool _paged, _outside; // The root is paged in a subquery; that subquery has been closed.

        // EXISTS guards not yet matched to their inner join, with the node each one names.
        private readonly Dictionary<AccessPredicate, int> _guards = new(ReferenceEqualityComparer.Instance);

        private static Dictionary<string, SqlParameterBinding> Bindings(SqlPlan plan)
        {
            var result = new Dictionary<string, SqlParameterBinding>(StringComparer.Ordinal);
            foreach (var p in plan.EffectiveParameters)
                if (!result.TryAdd(p.Name, p))
                    throw new Refused("sql.parameter");
            return result;
        }

        public AccessDescription Read()
        {
            Word("SELECT");
            var selected = new List<Selected>();
            // A selected subquery reads the tables named after it, so it is read once they are known.
            var deferred = new List<(int Index, int Start, int End)>();
            do
            {
                if (TrySymbol("("))
                {
                    var start = _at;
                    SkipGroup();
                    deferred.Add((selected.Count, start, _at));
                    Word("AS");
                    selected.Add(new Selected(0, "", Name(), null));
                }
                else
                {
                    var (alias, column) = Column();
                    Word("AS");
                    selected.Add(new Selected(alias, column, Name(), null));
                }
            } while (TrySymbol(","));

            Word("FROM");
            _paged = TrySymbol("(");
            var rootAlias = 0;
            if (_paged)
            {
                Word("SELECT");
                rootAlias = Alias();
                Symbol(".");
                Symbol("*");
                Word("FROM");
            }

            var root = ObjectName();
            _tables.Add(new Table { Object = root, Node = Alias() });

            void ReadDeferred()
            {
                var resume = _at;
                foreach (var (index, start, _) in deferred)
                {
                    _at = start;
                    var outer = new HashSet<int>();
                    var aggregate = Scalar(outer, 0);
                    selected[index] = selected[index] with { Alias = outer.Single(), Aggregate = aggregate };
                }

                _at = resume;
            }

            AccessOperand? limit = null, offset = null;
            var guards = new List<AccessPredicate>();
            (int Start, int End) sort = default;
            if (_paged)
            {
                if (_tables[0].Node != rootAlias) throw new Refused("sql.page");
                ReadDeferred();
                if (TryWord("WHERE")) Where(Or(0));
                guards.AddRange(_tables[0].Conditions.Where(_guards.ContainsKey));
                _tables[0].Conditions.RemoveAll(_guards.ContainsKey);
                var start = _at;
                ReadOrder(deferred, selected);
                sort = (start, _at);
                (limit, offset) = ReadPage();
                if (limit is null && offset is null) throw new Refused("sql.page");
                Symbol(")");
                if (Alias() != rootAlias) throw new Refused("sql.page");
                _outside = true;
            }

            while (Peek is { Kind: Kind.Word, Text: "INNER" or "LEFT" }) Join();
            if (!_paged) ReadDeferred();
            if (TryWord("WHERE")) Where(Or(0));

            if (_paged)
            {
                // The joined rows are sorted again, word for word as the page was.
                if (!Repeats(sort.Start, sort.End)) throw new Refused("sql.page");
                _at += sort.End - sort.Start;
                MatchGuards(_tables[0], guards, 1);
            }
            else
            {
                ReadOrder(deferred, selected);
                (limit, offset) = ReadPage();
            }

            if (_guards.Count != 0) throw new Refused("sql.page");
            if (Peek.Kind != Kind.End) throw new Refused("sql.syntax");
            if (_used.Count != _parameters.Count) throw new Refused("sql.parameter");

            var outputs = Outputs(selected);
            if (!_paged && (limit is not null || offset is not null) && _tables.Skip(1).Any(Multiplies))
                throw new Refused("sql.page");
            var scopes = _tables.Select(t => new AccessScope(t.Node, t.Parent, t.Object, t.Join, t.ParentColumn,
                t.ChildColumn, And(t.Conditions), t.OrderedBy)).ToArray();
            return new AccessDescription("read", _tables.Select(x => x.Object).Concat(_related)
                .Distinct(StringComparer.Ordinal).ToArray(), [], scopes, outputs, limit, offset);
        }

        private void ReadOrder(List<(int Index, int Start, int End)> deferred, List<Selected> selected)
        {
            if (!TryWord("ORDER")) return;
            Word("BY");
            do
            {
                int alias;
                var column = "";
                AccessOperand? aggregate = null;
                if (TrySymbol("("))
                {
                    // The sort repeats a selected subquery word for word, parameters included.
                    var repeated = deferred.FindIndex(x => Repeats(x.Start, x.End));
                    if (repeated >= 0)
                    {
                        var (index, start, end) = deferred[repeated];
                        _at += end - start;
                        aggregate = selected[index].Aggregate;
                        alias = selected[index].Alias;
                    }
                    else
                    {
                        var outer = new HashSet<int>();
                        aggregate = Scalar(outer, 0);
                        alias = outer.Single();
                    }
                }
                else (alias, column) = Column();

                var descending = !TryWord("ASC");
                if (descending) Word("DESC");
                Find(alias).OrderedBy.Add(new AccessOrder(column, descending, aggregate));
            } while (TrySymbol(","));
        }

        private (AccessOperand? Limit, AccessOperand? Offset) ReadPage()
        {
            AccessOperand? limit = null, offset = null;
            var limited = false;
            var unlimited = false;
            if (TryWord("LIMIT"))
            {
                // The largest limit stands for "no limit" before an offset. Both dialects accept it.
                if (TrySymbol("9223372036854775807")) unlimited = true;
                else limit = Pagination("__fg_limit", ExecutionContextKeys.PaginationLimit);
                limited = true;
            }

            if (TryWord("OFFSET"))
            {
                if (!limited && owner.Dialect == "sqlite") throw new Refused("sql.syntax");
                offset = Pagination("__fg_offset", ExecutionContextKeys.PaginationOffset);
            }
            else if (unlimited) throw new Refused("sql.syntax");

            return (limit, offset);
        }

        // Each inner join below a table needs exactly the guard that repeats it, down through its own joins.
        private void MatchGuards(Table parent, List<AccessPredicate> guards, int level)
        {
            var children = _tables.Where(x => x.Parent == parent.Node && x.Join == AccessJoin.Inner).ToArray();
            if (guards.Count != children.Length) throw new Refused("sql.page");
            foreach (var child in children)
            {
                var matches = guards.Where(x => _guards.TryGetValue(x, out var node) && node == child.Node).ToArray();
                if (matches.Length != 1) throw new Refused("sql.page");
                var rows = matches[0].Left!.Subquery!;
                var parts = Conjuncts(rows.Predicate).ToArray();
                var nested = parts.Where(_guards.ContainsKey).ToList();
                var own = parts.Where(x => !_guards.ContainsKey(x)).Select(x => Key(Relabel(x, -level, child.Node)));
                if (rows.Object != child.Object || rows.Column != child.ChildColumn ||
                    rows.Outer.Text != child.ParentColumn ||
                    rows.Outer.Node != (level == 1 ? parent.Node : 1 - level) ||
                    !own.Order(StringComparer.Ordinal).SequenceEqual(
                        child.Conditions.SelectMany(Conjuncts).Select(Key).Order(StringComparer.Ordinal)))
                    throw new Refused("sql.page");
                MatchGuards(child, nested, level + 1);
                _guards.Remove(matches[0]);
            }
        }

        private static IEnumerable<AccessPredicate> Conjuncts(AccessPredicate? p) =>
            p is null ? [] : p.Kind == "and" ? p.Children.SelectMany(Conjuncts) : [p];

        private static string Key(AccessPredicate p) => JsonSerializer.Serialize(p);

        private static AccessPredicate Relabel(AccessPredicate p, int from, int to)
        {
            AccessOperand? Operand(AccessOperand? o) =>
                o is { Kind: "column" } && o.Node == from ? o with { Node = to } : o;
            return new AccessPredicate(p.Kind, p.Children.Select(x => Relabel(x, from, to)).ToArray(),
                Operand(p.Left), Operand(p.Right));
        }

        // A join on anything but the child's primary key can repeat the parent's row.
        private bool Multiplies(Table table)
        {
            var binding = plan.Columns.FirstOrDefault(x => x.NodeId == table.Node && !x.IsCursor);
            if (binding is null) return true;
            var entity = owner.Metadata.GetEntity(binding.EntityId);
            var key = entity.Columns.FirstOrDefault(x => x.Id == entity.PrimaryKey?.ColumnId);
            return key?.EffectiveStorageName != table.ChildColumn;
        }

        // "(" is already read.
        private void SkipGroup()
        {
            for (var open = 1; open > 0; _at++)
            {
                if (Peek.Kind == Kind.End) throw new Refused("sql.syntax");
                if (Peek is { Kind: Kind.Symbol, Text: "(" }) open++;
                else if (Peek is { Kind: Kind.Symbol, Text: ")" }) open--;
            }
        }

        private bool Repeats(int start, int end) =>
            _at + (end - start) < _tokens.Count &&
            Enumerable.Range(0, end - start).All(i => _tokens[start + i] == _tokens[_at + i]);

        private void Join()
        {
            var optional = TryWord("LEFT");
            if (!optional) Word("INNER");
            Word("JOIN");
            var name = ObjectName();
            var table = new Table
            {
                Object = name, Node = Alias(), Join = optional ? AccessJoin.LeftOuter : AccessJoin.Inner
            };
            if (_tables.Any(x => x.Node == table.Node) || _tables.Count >= MaxAliases)
                throw new Refused("sql.join");

            Word("ON");
            var (left, parentColumn) = Column();
            Symbol("=");
            var (right, childColumn) = Column();
            // The parent's key is on the left and the joined table's on the right.
            var parent = _tables.FirstOrDefault(x => x.Node == left);
            if (right != table.Node || parent is null) throw new Refused("sql.join");
            // An inner join below an optional table would drop the rows the optional join keeps.
            if (!optional && parent.Join == AccessJoin.LeftOuter) throw new Refused("sql.join");
            table.Parent = left;
            table.ParentColumn = parentColumn;
            table.ChildColumn = childColumn;
            _tables.Add(table);

            if (!TryWord("AND")) return;
            Symbol("(");
            var extra = Or(0);
            Symbol(")");
            // In ON, a condition on any other alias does not limit that alias's rows.
            if (extra.Aliases.Any(x => x != table.Node)) throw new Refused("sql.join");
            table.Conditions.Add(extra.Predicate);
        }

        private void Where(Condition condition)
        {
            if (condition.Parts is { } parts && condition.Predicate.Kind == "and")
            {
                foreach (var part in parts) Where(part);
                return;
            }

            // A condition without a column can only belong somewhere when there is one table.
            var table = condition.Aliases.Count == 1 ? Find(condition.Aliases.First())
                : condition.Aliases.Count == 0 && _tables.Count == 1 ? _tables[0]
                : throw new Refused("sql.where");
            // In WHERE, a condition on an optional table also removes parent rows.
            if (table.Join == AccessJoin.LeftOuter) throw new Refused("sql.where");
            // What limits the page belongs inside its subquery.
            if (_outside && table == _tables[0]) throw new Refused("sql.page");
            table.Conditions.Add(condition.Predicate);
        }

        private Condition Or(int depth) => Group("OR", "or", depth, x => Group("AND", "and", x, Unary));

        private Condition Group(string word, string kind, int depth, Func<int, Condition> next)
        {
            var parts = new List<Condition> { next(depth) };
            while (TryWord(word)) parts.Add(next(depth));
            return parts.Count == 1
                ? parts[0]
                : new Condition(new AccessPredicate(kind, parts.Select(x => x.Predicate).ToArray()),
                    parts.SelectMany(x => x.Aliases).ToHashSet(), parts);
        }

        private Condition Unary(int depth)
        {
            if (depth > MaxDepth) throw new Refused("sql.limit");
            if (TryWord("NOT"))
            {
                if (TryWord("EXISTS"))
                {
                    var exists = Exists(depth);
                    return new Condition(new AccessPredicate("not", [exists.Predicate]), exists.Aliases, null);
                }

                Symbol("(");
                var inner = Or(depth + 1);
                Symbol(")");
                return new Condition(new AccessPredicate("not", [inner.Predicate]), inner.Aliases, null);
            }

            if (TryWord("EXISTS")) return Exists(depth);

            if (Peek is { Kind: Kind.Symbol, Text: "(" } && _tokens[_at + 1] is not { Kind: Kind.Word, Text: "SELECT" })
            {
                _at++;
                var inner = Or(depth + 1);
                Symbol(")");
                return inner;
            }

            var aliases = new HashSet<int>();
            var left = TrySymbol("(") ? Scalar(aliases, depth) : Operand(aliases);
            if (TryWord("IS"))
            {
                var negated = TryWord("NOT");
                Word("NULL");
                if (left.Kind != "column") throw new Refused("sql.syntax");
                return Compare(negated ? "neq" : "eq", left,
                    new AccessOperand("value", 0, AccessValue.Encode(null)), aliases);
            }

            if (TryWord("IN"))
            {
                if (left.Kind != "column") throw new Refused("sql.syntax");
                Symbol("(");
                var values = new List<object?>();
                do
                {
                    var binding = Use(Next(Kind.Parameter));
                    if (!IsFilterValue(binding)) throw new Refused("sql.parameter");
                    values.Add(binding.Value);
                } while (TrySymbol(","));

                Symbol(")");
                return Compare("in", left, new AccessOperand("value", 0, AccessValue.Encode(values)), aliases);
            }

            var op = Next(Kind.Symbol) switch
            {
                "=" => "eq",
                "<>" => "neq",
                ">" => "gt",
                ">=" => "gte",
                "<" => "lt",
                "<=" => "lte",
                _ => throw new Refused("sql.syntax")
            };
            return Compare(op, left, Operand(aliases), aliases);
        }

        private static Condition Compare(string kind, AccessOperand left, AccessOperand right, HashSet<int> aliases) =>
            new(new AccessPredicate(kind, [], left, right), aliases, null);

        private Condition Exists(int depth)
        {
            Symbol("(");
            Word("SELECT");
            Symbol("1");
            var aliases = new HashSet<int>();
            var rows = new AccessOperand("rows", 0, "", Subquery(aliases, depth, null, out var alias));
            var exists = new AccessPredicate("exists", [], rows);
            if (Numbered(alias, "g")) _guards.Add(exists, int.Parse(alias.AsSpan(1), CultureInfo.InvariantCulture));
            return new Condition(exists, aliases, null);
        }

        // "(" is already read.
        private AccessOperand Scalar(HashSet<int> aliases, int depth)
        {
            Word("SELECT");
            if (TryWord("COUNT"))
            {
                Symbol("(");
                Symbol("*");
                Symbol(")");
                return new AccessOperand("count", 0, "", Aggregated(aliases, depth, null));
            }

            var kind = TryWord("MIN") ? "min" : TryWord("MAX") ? "max" : throw new Refused("sql.syntax");
            Symbol("(");
            var alias = Name();
            Symbol(".");
            var column = Name();
            Symbol(")");
            return new AccessOperand(kind, 0, column, Aggregated(aliases, depth, alias));
        }

        private AccessSubquery Aggregated(HashSet<int> aliases, int depth, string? selected)
        {
            var rows = Subquery(aliases, depth, selected, out var alias);
            return Numbered(alias, "g") ? throw new Refused("sql.syntax") : rows;
        }

        // FROM to the closing parenthesis. The first condition must tie these rows to the level above.
        private AccessSubquery Subquery(HashSet<int> aliases, int depth, string? selected, out string alias)
        {
            if (depth >= MaxDepth) throw new Refused("sql.limit");
            Word("FROM");
            var name = ObjectName();
            alias = Name();
            if (!(IsSubqueryAlias(alias) || (_paged && !_outside && Numbered(alias, "g") && alias.Length < 6)) || _scopes.Contains(alias) || (selected is not null && selected != alias))
                throw new Refused("sql.syntax");
            _scopes.Add(alias);
            _related.Add(name);

            Word("WHERE");
            var first = Reference();
            Symbol("=");
            var second = Reference();
            var level = _scopes.Count;
            var (inner, outer) = first.Level == level ? (first, second) : (second, first);
            if (inner.Level != level || outer.Level != level - 1) throw new Refused("sql.subquery");
            if (outer.Level == 0) aliases.Add(outer.Node);

            var conditions = new List<AccessPredicate>();
            while (TryWord("AND")) conditions.Add(Unary(depth + 1).Predicate);
            Symbol(")");
            _scopes.RemoveAt(_scopes.Count - 1);
            return new AccessSubquery(name, new AccessOperand("column", outer.Node, outer.Column), inner.Column,
                And(conditions));
        }

        private static bool IsSubqueryAlias(string name) =>
            Numbered(name, "s") || Numbered(name, "a") ||
            (name.EndsWith("_agg", StringComparison.Ordinal) && Numbered(name[..^4], "a"));

        // A column of a table (level 0) or of a subquery in scope. Node is -level for the latter.
        private (int Level, int Node, string Column) Reference()
        {
            var index = Peek.Kind == Kind.Name ? _scopes.IndexOf(Peek.Text) : -1;
            if (index < 0)
            {
                var (alias, column) = Column();
                Find(alias);
                return (0, alias, column);
            }

            _at++;
            Symbol(".");
            return (index + 1, -(index + 1), Name());
        }

        private AccessOperand Operand(HashSet<int> aliases)
        {
            if (Peek.Kind == Kind.Name)
            {
                // Only the rows of the current level: a condition must not reach outward.
                var reference = Reference();
                if (reference.Level != _scopes.Count) throw new Refused("sql.subquery");
                if (reference.Level == 0) aliases.Add(reference.Node);
                return new AccessOperand("column", reference.Node, reference.Column);
            }

            var binding = Use(Next(Kind.Parameter));
            if (IsFilterValue(binding))
                // "= NULL" selects nothing, so it is not the same condition as IS NULL.
                return binding.Value is null
                    ? throw new Refused("sql.parameter")
                    : new AccessOperand("value", 0, AccessValue.Encode(binding.Value));
            if (!Numbered(binding.Name, "auth") || binding.Source is not null) throw new Refused("sql.parameter");
            if (binding.ContextPath is { } path)
                return binding.Value is null
                    ? new AccessOperand("context", 0, path)
                    : throw new Refused("sql.parameter");
            return new AccessOperand("value", 0, AccessValue.Encode(RuleConstant(binding.Value)));
        }

        private static bool IsFilterValue(SqlParameterBinding p) =>
            Numbered(p.Name, "p") && p.Source is null && p.ContextPath is null;

        // A row rule holds its constants as text. A bound value stands for that text only if the text would be
        // bound with the same type again; "5" bound as text, for instance, would not.
        private static string RuleConstant(object? value)
        {
            var text = value switch
            {
                bool b => b ? "true" : "false",
                int or long or decimal => Convert.ToString(value, CultureInfo.InvariantCulture)!,
                string s => s,
                _ => throw new Refused("sql.parameter")
            };
            object? again = text switch
            {
                "null" => null,
                "true" => true,
                "false" => false,
                _ when int.TryParse(text, NumberStyles.Integer, CultureInfo.InvariantCulture, out var i) => i,
                _ when long.TryParse(text, NumberStyles.Integer, CultureInfo.InvariantCulture, out var l) => l,
                _ when decimal.TryParse(text, NumberStyles.Number, CultureInfo.InvariantCulture, out var d) => d,
                _ => text
            };
            return Equals(again, value) ? text : throw new Refused("sql.parameter");
        }

        private AccessOperand Pagination(string name, string contextPath)
        {
            if (Next(Kind.Parameter) != name) throw new Refused("sql.parameter");
            var binding = Use(name);
            if (binding.ContextPath != contextPath || binding.Value is not null || binding.Source is not null)
                throw new Refused("sql.parameter");
            return new AccessOperand("context", 0, contextPath);
        }

        private SqlParameterBinding Use(string name) =>
            _parameters.TryGetValue(name, out var binding) && _used.Add(name)
                ? binding
                : throw new Refused("sql.parameter");

        // The provider maps each result name back to a field through the plan's bindings, so they must agree
        // with the text.
        private AccessOutput[] Outputs(List<Selected> selected)
        {
            if (plan.Columns.Count != selected.Count ||
                selected.Select(x => x.Name).Distinct(StringComparer.Ordinal).Count() != selected.Count)
                throw new Refused("sql.projection");
            var outputs = selected.Select(item =>
            {
                var matches = plan.Columns.Where(x => x.ResultName == item.Name).ToArray();
                if (matches.Length != 1 || matches[0].NodeId != item.Alias) throw new Refused("sql.projection");
                if (item.Aggregate is { } aggregate) return AggregateOutput(item, aggregate, matches[0]);
                if (matches[0].ColumnName != item.Column) throw new Refused("sql.projection");
                var entity = owner.Metadata.GetEntity(matches[0].EntityId);
                var field = entity.EffectiveFields.FirstOrDefault(x => x.Id == matches[0].FieldId);
                var column = entity.Columns.FirstOrDefault(x => x.Id == field?.Column?.ColumnId);
                if (column?.EffectiveStorageName != item.Column ||
                    Normalize(entity.EffectiveStorageName) != Find(item.Alias).Object)
                    throw new Refused("sql.projection");
                return new AccessOutput(item.Name, item.Alias, item.Column, matches[0].IsCursor);
            }).ToArray();
            if (plan.Pagination?.CursorValues.Any(c => selected.All(x => x.Name != c.ResultName)) == true)
                throw new Refused("sql.projection");
            return outputs;
        }

        // A computed column is only read as a cursor value, and its binding must name what it computes.
        private AccessOutput AggregateOutput(Selected item, AccessOperand aggregate, SqlColumnBinding binding)
        {
            var name = aggregate.Kind switch { "count" => "Count", "min" => "Min", _ => "Max" };
            var entity = owner.Metadata.GetEntity(binding.EntityId);
            var field = entity.EffectiveFields.FirstOrDefault(x => x.Id == binding.FieldId);
            var column = entity.Columns.FirstOrDefault(x => x.Id == field?.Column?.ColumnId);
            if (!binding.IsCursor || !string.Equals(binding.ColumnName, name, StringComparison.OrdinalIgnoreCase) || field is null ||
                Normalize(entity.EffectiveStorageName) != aggregate.Subquery!.Object ||
                (aggregate.Kind != "count" && column?.EffectiveStorageName != aggregate.Text))
                throw new Refused("sql.projection");
            return new AccessOutput(item.Name, item.Alias, "", true, aggregate);
        }

        private static string Normalize(string storageName) => string.Join(".",
            storageName.Split('.', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries));

        private static AccessPredicate? And(List<AccessPredicate> parts) =>
            parts.Count switch { 0 => null, 1 => parts[0], _ => new AccessPredicate("and", parts) };

        private Table Find(int alias) =>
            _tables.FirstOrDefault(x => x.Node == alias) ?? throw new Refused("sql.syntax");

        private static bool Numbered(string name, string prefix) =>
            name.Length > prefix.Length && name.StartsWith(prefix, StringComparison.Ordinal) &&
            name.AsSpan(prefix.Length).IndexOfAnyExceptInRange('0', '9') < 0;

        private string ObjectName()
        {
            var name = Name();
            while (TrySymbol(".")) name += "." + Name();
            return name;
        }

        private int Alias()
        {
            var name = Name();
            return Numbered(name, "t") && int.TryParse(name.AsSpan(1), out var n) && "t" + n == name
                ? n
                : throw new Refused("sql.syntax");
        }

        private (int Alias, string Column) Column()
        {
            var alias = Alias();
            Symbol(".");
            return (alias, Name());
        }

        private Token Peek => _tokens[_at];

        private string Next(Kind kind) =>
            Peek.Kind == kind ? _tokens[_at++].Text : throw new Refused("sql.syntax");

        private string Name() => Next(Kind.Name);

        private bool Try(Kind kind, string text)
        {
            if (Peek.Kind != kind || Peek.Text != text) return false;
            _at++;
            return true;
        }

        private bool TryWord(string word) => Try(Kind.Word, word);
        private bool TrySymbol(string symbol) => Try(Kind.Symbol, symbol);

        private void Word(string word)
        {
            if (!TryWord(word)) throw new Refused("sql.syntax");
        }

        private void Symbol(string symbol)
        {
            if (!TrySymbol(symbol)) throw new Refused("sql.syntax");
        }
    }
}
