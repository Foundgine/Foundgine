package com.foundgine.providers.storage.sql.security;

import com.foundgine.core.execution.AccessConformance;
import com.foundgine.core.execution.AccessConformance.ArtifactDigest;
import com.foundgine.core.execution.AccessConformance.ArtifactInspector;
import com.foundgine.core.execution.AccessConformance.Description;
import com.foundgine.core.execution.AccessConformance.Inspection;
import com.foundgine.core.execution.AccessConformance.Join;
import com.foundgine.core.execution.AccessConformance.Operand;
import com.foundgine.core.execution.AccessConformance.Order;
import com.foundgine.core.execution.AccessConformance.Output;
import com.foundgine.core.execution.AccessConformance.Predicate;
import com.foundgine.core.execution.AccessConformance.Scope;
import com.foundgine.core.execution.AccessConformance.Subquery;
import com.foundgine.core.execution.ExecutionContextKeys;
import com.foundgine.core.semantic.metadata.IMetadataProvider;
import com.foundgine.providers.storage.sql.SqlColumnBinding;
import com.foundgine.providers.storage.sql.SqlPlan;
import com.foundgine.providers.storage.sql.query.SqlParameterBinding;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;

/**
 * Says what a {@link SqlPlan}'s command text will do. It reads only a closed subset of what the Foundgine SQL
 * compiler writes and shares no code with that compiler. The only subqueries read are the correlated EXISTS,
 * COUNT(*), MIN and MAX forms of filters, ordering and the cursor columns of a page. Anything else is unprovable. A limit or offset is
 * read as one on root rows, so where a join can multiply them it must be written inside the root's own subquery.
 * The EXISTS guards there must each repeat an inner join, and then add nothing to what is read. Mirrors
 * SqlAccessInspector.cs; both run src/conformance/sql-access-inspector-vectors.json.
 */
public final class SqlAccessInspector implements ArtifactInspector {
    public enum SqlAccessDialect { POSTGRES, SQLITE }

    private static final int MAX_LENGTH = 65536;
    private static final int MAX_DEPTH = 32;
    private static final int MAX_ALIASES = 64;

    private final IMetadataProvider metadata;
    private final SqlAccessDialect dialect;

    public SqlAccessInspector(IMetadataProvider metadata, SqlAccessDialect dialect) {
        this.metadata = Objects.requireNonNull(metadata, "metadata");
        this.dialect = Objects.requireNonNull(dialect, "dialect");
    }

    @Override
    public String dialect() {
        return dialect == SqlAccessDialect.POSTGRES ? "postgresql" : "sqlite";
    }

    @Override
    public ArtifactDigest digest(Object artifact) {
        if (!(artifact instanceof SqlPlan plan)) throw new IllegalArgumentException("Not a SQL plan.");
        var structure = new StringBuilder();
        var parameters = new StringBuilder();
        add(structure, plan.commandText());
        for (var c : plan.columns()) {
            add(structure, c.resultName());
            add(structure, c.columnName());
            structure.append(c.nodeId()).append(',').append(c.entityId().value()).append(',')
                    .append(c.fieldId().value()).append(c.isCursor() ? '1' : '0').append(';');
        }
        add(structure, plan.pagination() == null || plan.pagination().after() == null
                ? "" : plan.pagination().after());
        // What goes into the cursor is part of what was approved.
        if (plan.pagination() != null) {
            structure.append(plan.pagination().first()).append(';');
            for (var c : plan.pagination().cursorValues()) {
                add(structure, c.resultName());
                add(structure, c.clrType().getName());
                structure.append(c.direction().ordinal()).append(';');
            }
        }
        for (var p : plan.effectiveParameters()) {
            add(parameters, p.name());
            add(parameters, p.contextPath() == null ? "" : p.contextPath());
            add(parameters, AccessConformance.encodeValue(p.value()));
        }
        return new ArtifactDigest(hash(structure), hash(parameters));
    }

    private static void add(StringBuilder b, String s) {
        b.append(s.length()).append(':').append(s);
    }

    private static String hash(StringBuilder b) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(b.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable.", impossible);
        }
    }

    @Override
    public Inspection inspect(Object artifact) {
        if (!(artifact instanceof SqlPlan plan)) return Inspection.unprovable("sql.artifact");
        if (plan.commandText().length() > MAX_LENGTH) return Inspection.unprovable("sql.limit");
        if (plan.pagination() != null && plan.pagination().after() != null)
            return Inspection.unprovable("sql.cursor");
        try {
            return new Inspection(new Parser(plan).read(), null);
        } catch (Refused e) {
            return Inspection.unprovable(e.getMessage());
        }
    }

    private static final class Refused extends RuntimeException {
        Refused(String reason) {
            super(reason, null, false, false);
        }
    }

    private enum Kind { NAME, WORD, PARAMETER, SYMBOL, END }

    private record Token(Kind kind, String text) {}

    private static boolean upper(char c) {
        return c >= 'A' && c <= 'Z';
    }

    private static boolean word(char c) {
        return upper(c) || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_';
    }

    private static List<Token> tokenize(String sql) {
        var tokens = new ArrayList<Token>();
        int i = 0;
        while (i < sql.length()) {
            char c = sql.charAt(i);
            if (c == ' ') {
                i++;
            } else if (c == '"') {
                var name = new StringBuilder();
                for (i++; ; i++) {
                    if (i >= sql.length() || sql.charAt(i) == '\0') throw new Refused("sql.syntax");
                    if (sql.charAt(i) != '"') name.append(sql.charAt(i));
                    else if (i + 1 < sql.length() && sql.charAt(i + 1) == '"') name.append(sql.charAt(++i));
                    else break;
                }
                if (name.isEmpty()) throw new Refused("sql.syntax");
                tokens.add(new Token(Kind.NAME, name.toString()));
                i++;
            } else if (c == '@') {
                int start = ++i;
                while (i < sql.length() && word(sql.charAt(i))) i++;
                if (i == start) throw new Refused("sql.syntax");
                tokens.add(new Token(Kind.PARAMETER, sql.substring(start, i)));
            } else if (upper(c)) {
                int start = i;
                while (i < sql.length() && upper(sql.charAt(i))) i++;
                tokens.add(new Token(Kind.WORD, sql.substring(start, i)));
            } else {
                String two = i + 1 < sql.length() ? sql.substring(i, i + 2) : "";
                String symbol;
                if (two.equals("<>") || two.equals(">=") || two.equals("<=")) symbol = two;
                else if (sql.startsWith("9223372036854775807", i)) symbol = "9223372036854775807";
                else if ("(),.=<>*1".indexOf(c) >= 0) symbol = String.valueOf(c);
                else throw new Refused("sql.syntax");
                tokens.add(new Token(Kind.SYMBOL, symbol));
                i += symbol.length();
            }
        }
        tokens.add(new Token(Kind.END, ""));
        return tokens;
    }

    /** A condition with the aliases it reads, so that it can be given to the right scope. */
    private record Condition(Predicate predicate, Set<Integer> aliases, List<Condition> parts) {}

    private static final class Table {
        final String object;
        final int node;
        Integer parent;
        Join join = Join.ROOT;
        String parentColumn;
        String childColumn;
        final List<Predicate> conditions = new ArrayList<>();
        final List<Order> orderedBy = new ArrayList<>();

        Table(String object, int node) {
            this.object = object;
            this.node = node;
        }
    }

    private record Selected(int alias, String column, String name, Operand aggregate) {}

    private record Span(int index, int start, int end) {}

    private record Reference(int alias, String column) {}

    private record Scoped(int level, int node, String column) {}

    private final class Parser {
        private final SqlPlan plan;
        private final List<Token> tokens;
        private final Map<String, SqlParameterBinding> parameters = new HashMap<>();
        private final Set<String> used = new HashSet<>();
        private final List<Table> tables = new ArrayList<>();
        private final List<String> scopes = new ArrayList<>(); // Aliases of open subqueries, outermost first.
        private final Set<String> related = new LinkedHashSet<>();
        private int at;
        private Integer guardAlias;
        private boolean paged; // The root is paged in a subquery.
        private boolean outside; // That subquery has been closed.
        // EXISTS guards not yet matched to their inner join, with the node each one names.
        private final Map<Predicate, Integer> guards = new IdentityHashMap<>();

        Parser(SqlPlan plan) {
            this.plan = plan;
            this.tokens = tokenize(plan.commandText());
            for (var p : plan.effectiveParameters())
                if (parameters.put(p.name(), p) != null) throw new Refused("sql.parameter");
        }

        Description read() {
            expectWord("SELECT");
            var selected = new ArrayList<Selected>();
            // A selected subquery reads the tables named after it, so it is read once they are known.
            var deferred = new ArrayList<Span>();
            do {
                if (trySymbol("(")) {
                    int start = at;
                    skipGroup();
                    deferred.add(new Span(selected.size(), start, at));
                    expectWord("AS");
                    selected.add(new Selected(0, "", name(), null));
                } else {
                    var column = column();
                    expectWord("AS");
                    selected.add(new Selected(column.alias(), column.column(), name(), null));
                }
            } while (trySymbol(","));

            expectWord("FROM");
            paged = trySymbol("(");
            int rootAlias = 0;
            if (paged) {
                expectWord("SELECT");
                rootAlias = alias();
                symbol(".");
                symbol("*");
                expectWord("FROM");
            }

            var root = objectName();
            tables.add(new Table(root, alias()));

            var rootGuards = new ArrayList<Predicate>();
            int sortStart = 0;
            int sortEnd = 0;
            Operand[] page = null;
            if (paged) {
                var table = tables.get(0);
                if (table.node != rootAlias) throw new Refused("sql.page");
                readDeferred(deferred, selected);
                if (tryWord("WHERE")) where(or(0));
                table.conditions.stream().filter(guards::containsKey).forEach(rootGuards::add);
                table.conditions.removeIf(guards::containsKey);
                sortStart = at;
                readOrder(deferred, selected);
                sortEnd = at;
                page = readPage();
                if (page[0] == null && page[1] == null) throw new Refused("sql.page");
                symbol(")");
                if (alias() != rootAlias) throw new Refused("sql.page");
                outside = true;
            }

            while (peek().kind() == Kind.WORD && (peek().text().equals("INNER") || peek().text().equals("LEFT")))
                join();
            if (!paged) readDeferred(deferred, selected);
            if (tryWord("WHERE")) where(or(0));

            if (paged) {
                // The joined rows are sorted again, word for word as the page was.
                var sort = new Span(0, sortStart, sortEnd);
                if (!repeats(sort)) throw new Refused("sql.page");
                at += sortEnd - sortStart;
                matchGuards(tables.get(0), rootGuards, 1);
            } else {
                readOrder(deferred, selected);
                page = readPage();
            }

            if (!guards.isEmpty()) throw new Refused("sql.page");
            Operand limit = page[0];
            Operand offset = page[1];
            if (peek().kind() != Kind.END) throw new Refused("sql.syntax");
            if (used.size() != parameters.size()) throw new Refused("sql.parameter");

            var outputs = outputs(selected);
            if (!paged && (limit != null || offset != null) && tables.stream().skip(1).anyMatch(this::multiplies))
                throw new Refused("sql.page");
            var limits = tables.stream()
                    .map(t -> new Scope(t.node, t.parent, t.object, t.join, t.parentColumn, t.childColumn,
                            and(t.conditions), t.orderedBy))
                    .toList();
            var objects = Stream.concat(tables.stream().map(t -> t.object), related.stream()).distinct().toList();
            return new Description("read", objects, List.of(), limits, outputs, limit, offset);
        }

        private void readDeferred(List<Span> deferred, List<Selected> selected) {
            int resume = at;
            for (var span : deferred) {
                at = span.start();
                var outer = new LinkedHashSet<Integer>();
                var aggregate = scalar(outer, 0);
                selected.set(span.index(), new Selected(outer.iterator().next(), "",
                        selected.get(span.index()).name(), aggregate));
            }
            at = resume;
        }

        private void readOrder(List<Span> deferred, List<Selected> selected) {
            if (!tryWord("ORDER")) return;
            expectWord("BY");
            do {
                int alias;
                String sorted = "";
                Operand aggregate = null;
                if (trySymbol("(")) {
                    // The sort repeats a selected subquery word for word, parameters included.
                    var repeated = deferred.stream().filter(this::repeats).findFirst().orElse(null);
                    if (repeated != null) {
                        at += repeated.end() - repeated.start();
                        aggregate = selected.get(repeated.index()).aggregate();
                        alias = selected.get(repeated.index()).alias();
                    } else {
                        var outer = new LinkedHashSet<Integer>();
                        aggregate = scalar(outer, 0);
                        alias = outer.iterator().next();
                    }
                } else {
                    var column = column();
                    alias = column.alias();
                    sorted = column.column();
                }
                boolean descending = !tryWord("ASC");
                if (descending) expectWord("DESC");
                find(alias).orderedBy.add(new Order(sorted, descending, aggregate));
            } while (trySymbol(","));
        }

        // The limit and the offset, each null when absent.
        private Operand[] readPage() {
            Operand limit = null;
            Operand offset = null;
            boolean limited = false;
            boolean unlimited = false;
            if (tryWord("LIMIT")) {
                // The largest limit stands for "no limit" before an offset. Both dialects accept it.
                if (trySymbol("9223372036854775807")) unlimited = true;
                else limit = pagination("__fg_limit", ExecutionContextKeys.PAGINATION_LIMIT);
                limited = true;
            }

            if (tryWord("OFFSET")) {
                if (!limited && dialect == SqlAccessDialect.SQLITE) throw new Refused("sql.syntax");
                offset = pagination("__fg_offset", ExecutionContextKeys.PAGINATION_OFFSET);
            } else if (unlimited) throw new Refused("sql.syntax");

            return new Operand[] {limit, offset};
        }

        // Each inner join below a table needs exactly the guard that repeats it, down through its own joins.
        private void matchGuards(Table parent, List<Predicate> found, int level) {
            var children = tables.stream()
                    .filter(x -> x.parent != null && x.parent == parent.node && x.join == Join.INNER)
                    .toList();
            if (found.size() != children.size()) throw new Refused("sql.page");
            for (var child : children) {
                var matches = found.stream()
                        .filter(x -> Objects.equals(guards.get(x), child.node))
                        .toList();
                if (matches.size() != 1) throw new Refused("sql.page");
                var rows = matches.get(0).left().subquery();
                var nested = new ArrayList<Predicate>();
                var own = new ArrayList<Predicate>();
                for (var part : conjuncts(rows.predicate()))
                    if (guards.containsKey(part)) nested.add(part);
                    else own.add(relabel(part, -level, child.node));
                var expected = new ArrayList<Predicate>();
                child.conditions.forEach(x -> expected.addAll(conjuncts(x)));
                boolean same = own.size() == expected.size();
                for (var part : own) same &= expected.remove(part);
                if (!same
                        || !rows.object().equals(child.object)
                        || !rows.column().equals(child.childColumn)
                        || !rows.outer().text().equals(child.parentColumn)
                        || rows.outer().node() != (level == 1 ? parent.node : 1 - level))
                    throw new Refused("sql.page");
                matchGuards(child, nested, level + 1);
                guards.remove(matches.get(0));
            }
        }

        private List<Predicate> conjuncts(Predicate p) {
            if (p == null) return List.of();
            if (!p.kind().equals("and")) return List.of(p);
            return p.children().stream().flatMap(x -> conjuncts(x).stream()).toList();
        }

        private Predicate relabel(Predicate p, int from, int to) {
            return new Predicate(p.kind(), p.children().stream().map(x -> relabel(x, from, to)).toList(),
                    relabel(p.left(), from, to), relabel(p.right(), from, to));
        }

        private Operand relabel(Operand o, int from, int to) {
            return o != null && o.kind().equals("column") && o.node() == from
                    ? new Operand("column", to, o.text())
                    : o;
        }

        // A join on anything but the child's primary key can repeat the parent's row.
        private boolean multiplies(Table table) {
            var binding = plan.columns().stream()
                    .filter(x -> x.nodeId() == table.node && !x.isCursor())
                    .findFirst()
                    .orElse(null);
            if (binding == null) return true;
            var entity = metadata.getEntity(binding.entityId());
            var primary = entity.primaryKey();
            return primary == null || entity.columns().stream()
                    .noneMatch(x -> x.id().equals(primary.columnId())
                            && x.effectiveStorageName().equals(table.childColumn));
        }

        // "(" is already read.
        private void skipGroup() {
            for (int open = 1; open > 0; at++) {
                if (peek().kind() == Kind.END) throw new Refused("sql.syntax");
                if (peek().kind() == Kind.SYMBOL && peek().text().equals("(")) open++;
                else if (peek().kind() == Kind.SYMBOL && peek().text().equals(")")) open--;
            }
        }

        private boolean repeats(Span span) {
            int length = span.end() - span.start();
            return at + length < tokens.size()
                    && tokens.subList(span.start(), span.end()).equals(tokens.subList(at, at + length));
        }

        private void join() {
            boolean optional = tryWord("LEFT");
            if (!optional) expectWord("INNER");
            expectWord("JOIN");
            var object = objectName();
            var table = new Table(object, alias());
            table.join = optional ? Join.LEFT_OUTER : Join.INNER;
            if (tables.stream().anyMatch(x -> x.node == table.node) || tables.size() >= MAX_ALIASES)
                throw new Refused("sql.join");

            expectWord("ON");
            var left = column();
            symbol("=");
            var right = column();
            // The parent's key is on the left and the joined table's on the right.
            var parent = tables.stream().filter(x -> x.node == left.alias()).findFirst().orElse(null);
            if (right.alias() != table.node || parent == null) throw new Refused("sql.join");
            // An inner join below an optional table would drop the rows the optional join keeps.
            if (!optional && parent.join == Join.LEFT_OUTER) throw new Refused("sql.join");
            table.parent = left.alias();
            table.parentColumn = left.column();
            table.childColumn = right.column();
            tables.add(table);

            if (!tryWord("AND")) return;
            symbol("(");
            var extra = or(0);
            symbol(")");
            // In ON, a condition on any other alias does not limit that alias's rows.
            if (extra.aliases().stream().anyMatch(x -> x != table.node)) throw new Refused("sql.join");
            table.conditions.add(extra.predicate());
        }

        private void where(Condition condition) {
            if (condition.parts() != null && condition.predicate().kind().equals("and")) {
                condition.parts().forEach(this::where);
                return;
            }
            // A condition without a column can only belong somewhere when there is one table.
            Table table;
            if (condition.aliases().size() == 1) table = find(condition.aliases().iterator().next());
            else if (condition.aliases().isEmpty() && tables.size() == 1) table = tables.get(0);
            else throw new Refused("sql.where");
            // In WHERE, a condition on an optional table also removes parent rows.
            if (table.join == Join.LEFT_OUTER) throw new Refused("sql.where");
            // What limits the page belongs inside its subquery.
            if (outside && table == tables.get(0)) throw new Refused("sql.page");
            table.conditions.add(condition.predicate());
        }

        private Condition or(int depth) {
            var parts = new ArrayList<Condition>();
            do parts.add(and(depth)); while (tryWord("OR"));
            return group("or", parts);
        }

        private Condition and(int depth) {
            var parts = new ArrayList<Condition>();
            do parts.add(unary(depth)); while (tryWord("AND"));
            return group("and", parts);
        }

        private Condition group(String kind, List<Condition> parts) {
            if (parts.size() == 1) return parts.get(0);
            var aliases = new LinkedHashSet<Integer>();
            parts.forEach(x -> aliases.addAll(x.aliases()));
            var predicate = new Predicate(kind, parts.stream().map(Condition::predicate).toList(), null, null);
            return new Condition(predicate, aliases, parts);
        }

        private Condition unary(int depth) {
            if (depth > MAX_DEPTH) throw new Refused("sql.limit");
            if (tryWord("NOT")) {
                if (tryWord("EXISTS")) {
                    var exists = exists(depth);
                    return new Condition(new Predicate("not", List.of(exists.predicate()), null, null),
                            exists.aliases(), null);
                }
                symbol("(");
                var inner = or(depth + 1);
                symbol(")");
                return new Condition(new Predicate("not", List.of(inner.predicate()), null, null),
                        inner.aliases(), null);
            }
            if (tryWord("EXISTS")) return exists(depth);
            if (peek().kind() == Kind.SYMBOL && peek().text().equals("(")
                    && !(tokens.get(at + 1).kind() == Kind.WORD && tokens.get(at + 1).text().equals("SELECT"))) {
                at++;
                var inner = or(depth + 1);
                symbol(")");
                return inner;
            }

            var aliases = new LinkedHashSet<Integer>();
            var left = trySymbol("(") ? scalar(aliases, depth) : operand(aliases);
            if (tryWord("IS")) {
                boolean negated = tryWord("NOT");
                expectWord("NULL");
                if (!left.kind().equals("column")) throw new Refused("sql.syntax");
                return compare(negated ? "neq" : "eq", left,
                        new Operand("value", 0, AccessConformance.encodeValue(null)), aliases);
            }
            if (tryWord("IN")) {
                if (!left.kind().equals("column")) throw new Refused("sql.syntax");
                symbol("(");
                var values = new ArrayList<Object>();
                do {
                    var binding = use(next(Kind.PARAMETER));
                    if (!isFilterValue(binding)) throw new Refused("sql.parameter");
                    values.add(binding.value());
                } while (trySymbol(","));
                symbol(")");
                return compare("in", left, new Operand("value", 0, AccessConformance.encodeValue(values)), aliases);
            }

            var op = switch (next(Kind.SYMBOL)) {
                case "=" -> "eq";
                case "<>" -> "neq";
                case ">" -> "gt";
                case ">=" -> "gte";
                case "<" -> "lt";
                case "<=" -> "lte";
                default -> throw new Refused("sql.syntax");
            };
            return compare(op, left, operand(aliases), aliases);
        }

        private Condition compare(String kind, Operand left, Operand right, Set<Integer> aliases) {
            return new Condition(new Predicate(kind, List.of(), left, right), aliases, null);
        }

        private Condition exists(int depth) {
            symbol("(");
            expectWord("SELECT");
            symbol("1");
            var aliases = new LinkedHashSet<Integer>();
            var rows = new Operand("rows", 0, "", subquery(aliases, depth, null, true));
            var exists = new Predicate("exists", List.of(), rows, null);
            if (guardAlias != null) {
                guards.put(exists, guardAlias);
                guardAlias = null;
            }
            return new Condition(exists, aliases, null);
        }

        // "(" is already read.
        private Operand scalar(Set<Integer> aliases, int depth) {
            expectWord("SELECT");
            if (tryWord("COUNT")) {
                symbol("(");
                symbol("*");
                symbol(")");
                return new Operand("count", 0, "", subquery(aliases, depth, null, false));
            }
            String kind;
            if (tryWord("MIN")) kind = "min";
            else if (tryWord("MAX")) kind = "max";
            else throw new Refused("sql.syntax");
            symbol("(");
            var alias = name();
            symbol(".");
            var column = name();
            symbol(")");
            return new Operand(kind, 0, column, subquery(aliases, depth, alias, false));
        }

        // FROM to the closing parenthesis. The first condition must tie these rows to the level above.
        private Subquery subquery(Set<Integer> aliases, int depth, String selected, boolean existence) {
            if (depth >= MAX_DEPTH) throw new Refused("sql.limit");
            expectWord("FROM");
            var object = objectName();
            var alias = name();
            boolean guard = existence && paged && !outside && numbered(alias, "g") && alias.length() < 6;
            if (!(isSubqueryAlias(alias) || guard) || scopes.contains(alias) || (selected != null && !selected.equals(alias)))
                throw new Refused("sql.syntax");
            scopes.add(alias);
            related.add(object);

            expectWord("WHERE");
            var first = reference();
            symbol("=");
            var second = reference();
            int level = scopes.size();
            var inner = first.level() == level ? first : second;
            var outer = first.level() == level ? second : first;
            if (inner.level() != level || outer.level() != level - 1) throw new Refused("sql.subquery");
            if (outer.level() == 0) aliases.add(outer.node());

            var conditions = new ArrayList<Predicate>();
            while (tryWord("AND")) conditions.add(unary(depth + 1).predicate());
            symbol(")");
            scopes.remove(scopes.size() - 1);
            // Set after any nested subquery, so that the caller reads this one's.
            guardAlias = guard ? Integer.valueOf(alias.substring(1)) : null;
            return new Subquery(object, new Operand("column", outer.node(), outer.column()), inner.column(),
                    and(conditions));
        }

        private boolean isSubqueryAlias(String name) {
            return numbered(name, "s") || numbered(name, "a")
                    || (name.endsWith("_agg") && numbered(name.substring(0, name.length() - 4), "a"));
        }

        // A column of a table (level 0) or of a subquery in scope. Node is -level for the latter.
        private Scoped reference() {
            int index = peek().kind() == Kind.NAME ? scopes.indexOf(peek().text()) : -1;
            if (index < 0) {
                var column = column();
                find(column.alias());
                return new Scoped(0, column.alias(), column.column());
            }
            at++;
            symbol(".");
            return new Scoped(index + 1, -(index + 1), name());
        }

        private Operand operand(Set<Integer> aliases) {
            if (peek().kind() == Kind.NAME) {
                // Only the rows of the current level: a condition must not reach outward.
                var reference = reference();
                if (reference.level() != scopes.size()) throw new Refused("sql.subquery");
                if (reference.level() == 0) aliases.add(reference.node());
                return new Operand("column", reference.node(), reference.column());
            }
            var binding = use(next(Kind.PARAMETER));
            if (isFilterValue(binding)) {
                // "= NULL" selects nothing, so it is not the same condition as IS NULL.
                if (binding.value() == null) throw new Refused("sql.parameter");
                return new Operand("value", 0, AccessConformance.encodeValue(binding.value()));
            }
            if (!numbered(binding.name(), "auth") || binding.source() != null) throw new Refused("sql.parameter");
            if (binding.contextPath() != null) {
                if (binding.value() != null) throw new Refused("sql.parameter");
                return new Operand("context", 0, binding.contextPath());
            }
            return new Operand("value", 0, AccessConformance.encodeValue(ruleConstant(binding.value())));
        }

        private boolean isFilterValue(SqlParameterBinding p) {
            return numbered(p.name(), "p") && p.source() == null && p.contextPath() == null;
        }

        // A row rule holds its constants as text. A bound value stands for that text only if the text would be
        // bound with the same type again; "5" bound as text, for instance, would not.
        private String ruleConstant(Object value) {
            String text;
            if (value instanceof BigDecimal d) text = d.toPlainString();
            else if (value instanceof Boolean || value instanceof Integer || value instanceof Long
                    || value instanceof String) text = value.toString();
            else throw new Refused("sql.parameter");
            if (!Objects.equals(parse(text), value)) throw new Refused("sql.parameter");
            return text;
        }

        private Object parse(String text) {
            if (text.equals("null")) return null;
            if (text.equals("true")) return true;
            if (text.equals("false")) return false;
            try {
                return Integer.parseInt(text);
            } catch (NumberFormatException notAnInt) {
                // try the next type
            }
            try {
                return Long.parseLong(text);
            } catch (NumberFormatException notALong) {
                // try the next type
            }
            try {
                return new BigDecimal(text);
            } catch (NumberFormatException notADecimal) {
                return text;
            }
        }

        private Operand pagination(String name, String contextPath) {
            if (!next(Kind.PARAMETER).equals(name)) throw new Refused("sql.parameter");
            var binding = use(name);
            if (!contextPath.equals(binding.contextPath()) || binding.value() != null || binding.source() != null)
                throw new Refused("sql.parameter");
            return new Operand("context", 0, contextPath);
        }

        private SqlParameterBinding use(String name) {
            var binding = parameters.get(name);
            if (binding == null || !used.add(name)) throw new Refused("sql.parameter");
            return binding;
        }

        // The provider maps each result name back to a field through the plan's bindings, so they must agree
        // with the text.
        private List<Output> outputs(List<Selected> selected) {
            if (plan.columns().size() != selected.size()
                    || selected.stream().map(Selected::name).distinct().count() != selected.size())
                throw new Refused("sql.projection");
            var outputs = new ArrayList<Output>();
            for (var item : selected) {
                var matches = plan.columns().stream().filter(x -> x.resultName().equals(item.name())).toList();
                if (matches.size() != 1 || matches.get(0).nodeId() != item.alias())
                    throw new Refused("sql.projection");
                if (item.aggregate() != null) {
                    outputs.add(aggregateOutput(item, matches.get(0)));
                    continue;
                }
                if (!matches.get(0).columnName().equals(item.column())) throw new Refused("sql.projection");
                var entity = metadata.getEntity(matches.get(0).entityId());
                var field = entity.effectiveFields().stream()
                        .filter(x -> x.id().equals(matches.get(0).fieldId())).findFirst().orElse(null);
                var column = field == null || field.column() == null ? null : entity.columns().stream()
                        .filter(x -> x.id().equals(field.column().columnId())).findFirst().orElse(null);
                if (column == null || !column.effectiveStorageName().equals(item.column())
                        || !normalize(entity.effectiveStorageName()).equals(find(item.alias()).object))
                    throw new Refused("sql.projection");
                outputs.add(new Output(item.name(), item.alias(), item.column(), matches.get(0).isCursor(), null));
            }
            if (plan.pagination() != null && plan.pagination().cursorValues().stream()
                    .anyMatch(c -> selected.stream().noneMatch(x -> x.name().equals(c.resultName()))))
                throw new Refused("sql.projection");
            return outputs;
        }

        // A computed column is only read as a cursor value, and its binding must name what it computes.
        private Output aggregateOutput(Selected item, SqlColumnBinding binding) {
            var aggregate = item.aggregate();
            var name = switch (aggregate.kind()) {
                case "count" -> "Count";
                case "min" -> "Min";
                default -> "Max";
            };
            var entity = metadata.getEntity(binding.entityId());
            var field = entity.effectiveFields().stream()
                    .filter(x -> x.id().equals(binding.fieldId())).findFirst().orElse(null);
            var column = field == null || field.column() == null ? null : entity.columns().stream()
                    .filter(x -> x.id().equals(field.column().columnId())).findFirst().orElse(null);
            if (!binding.isCursor() || !binding.columnName().equalsIgnoreCase(name) || field == null
                    || !normalize(entity.effectiveStorageName()).equals(aggregate.subquery().object())
                    || (!aggregate.kind().equals("count")
                            && (column == null || !column.effectiveStorageName().equals(aggregate.text()))))
                throw new Refused("sql.projection");
            return new Output(item.name(), item.alias(), "", true, aggregate);
        }

        private String normalize(String storageName) {
            return String.join(".", Arrays.stream(storageName.split("\\."))
                    .map(String::strip).filter(x -> !x.isEmpty()).toList());
        }

        private Predicate and(List<Predicate> parts) {
            if (parts.isEmpty()) return null;
            return parts.size() == 1 ? parts.get(0) : new Predicate("and", parts, null, null);
        }

        private Table find(int alias) {
            return tables.stream().filter(x -> x.node == alias).findFirst()
                    .orElseThrow(() -> new Refused("sql.syntax"));
        }

        private boolean numbered(String name, String prefix) {
            return name.length() > prefix.length() && name.startsWith(prefix)
                    && name.substring(prefix.length()).chars().allMatch(c -> c >= '0' && c <= '9');
        }

        private String objectName() {
            var name = new StringBuilder(name());
            while (trySymbol(".")) name.append('.').append(name());
            return name.toString();
        }

        private int alias() {
            var name = name();
            if (numbered(name, "t")) {
                try {
                    int n = Integer.parseInt(name.substring(1));
                    if (name.equals("t" + n)) return n;
                } catch (NumberFormatException tooLarge) {
                    throw new Refused("sql.syntax");
                }
            }
            throw new Refused("sql.syntax");
        }

        private Reference column() {
            int alias = alias();
            symbol(".");
            return new Reference(alias, name());
        }

        private Token peek() {
            return tokens.get(at);
        }

        private String next(Kind kind) {
            if (peek().kind() != kind) throw new Refused("sql.syntax");
            return tokens.get(at++).text();
        }

        private String name() {
            return next(Kind.NAME);
        }

        private boolean take(Kind kind, String text) {
            if (peek().kind() != kind || !peek().text().equals(text)) return false;
            at++;
            return true;
        }

        private boolean tryWord(String text) {
            return take(Kind.WORD, text);
        }

        private boolean trySymbol(String text) {
            return take(Kind.SYMBOL, text);
        }

        private void expectWord(String text) {
            if (!tryWord(text)) throw new Refused("sql.syntax");
        }

        private void symbol(String text) {
            if (!trySymbol(text)) throw new Refused("sql.syntax");
        }
    }
}
