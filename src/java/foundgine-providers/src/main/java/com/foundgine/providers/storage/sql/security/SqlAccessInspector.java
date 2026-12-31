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
import com.foundgine.core.execution.ExecutionContextKeys;
import com.foundgine.core.semantic.metadata.IMetadataProvider;
import com.foundgine.providers.storage.sql.SqlPlan;
import com.foundgine.providers.storage.sql.query.SqlParameterBinding;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Says what a {@link SqlPlan}'s command text will do. It reads only a closed subset of what the Foundgine SQL
 * compiler writes and shares no code with that compiler. Anything else is unprovable. Mirrors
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
                if (two.equals("<>") || two.equals(">=") || two.equals("<=") || two.equals("-1")) symbol = two;
                else if ("(),.=<>".indexOf(c) >= 0) symbol = String.valueOf(c);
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

    private record Selected(int alias, String column, String name) {}

    private record Reference(int alias, String column) {}

    private final class Parser {
        private final SqlPlan plan;
        private final List<Token> tokens;
        private final Map<String, SqlParameterBinding> parameters = new HashMap<>();
        private final Set<String> used = new HashSet<>();
        private final List<Table> tables = new ArrayList<>();
        private int at;

        Parser(SqlPlan plan) {
            this.plan = plan;
            this.tokens = tokenize(plan.commandText());
            for (var p : plan.effectiveParameters())
                if (parameters.put(p.name(), p) != null) throw new Refused("sql.parameter");
        }

        Description read() {
            expectWord("SELECT");
            var selected = new ArrayList<Selected>();
            do {
                var column = column();
                expectWord("AS");
                selected.add(new Selected(column.alias(), column.column(), name()));
            } while (trySymbol(","));

            expectWord("FROM");
            var root = objectName();
            tables.add(new Table(root, alias()));

            while (peek().kind() == Kind.WORD && (peek().text().equals("INNER") || peek().text().equals("LEFT")))
                join();

            if (tryWord("WHERE")) where(or(0));

            if (tryWord("ORDER")) {
                expectWord("BY");
                do {
                    var column = column();
                    boolean descending = !tryWord("ASC");
                    if (descending) expectWord("DESC");
                    find(column.alias()).orderedBy.add(new Order(column.column(), descending));
                } while (trySymbol(","));
            }

            Operand limit = null;
            Operand offset = null;
            boolean limited = false;
            boolean unlimited = false;
            if (tryWord("LIMIT")) {
                // "No limit" before an offset is SQLite's spelling; PostgreSQL rejects a negative limit.
                if (dialect == SqlAccessDialect.SQLITE && trySymbol("-1")) unlimited = true;
                else limit = pagination("__fg_limit", ExecutionContextKeys.PAGINATION_LIMIT);
                limited = true;
            }

            if (tryWord("OFFSET")) {
                if (!limited && dialect == SqlAccessDialect.SQLITE) throw new Refused("sql.syntax");
                offset = pagination("__fg_offset", ExecutionContextKeys.PAGINATION_OFFSET);
            } else if (unlimited) throw new Refused("sql.syntax");

            if (peek().kind() != Kind.END) throw new Refused("sql.syntax");
            if (used.size() != parameters.size()) throw new Refused("sql.parameter");

            var outputs = outputs(selected);
            var scopes = tables.stream()
                    .map(t -> new Scope(t.node, t.parent, t.object, t.join, t.parentColumn, t.childColumn,
                            and(t.conditions), t.orderedBy))
                    .toList();
            var objects = tables.stream().map(t -> t.object).distinct().toList();
            return new Description("read", objects, List.of(), scopes, outputs, limit, offset);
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
                symbol("(");
                var inner = or(depth + 1);
                symbol(")");
                return new Condition(new Predicate("not", List.of(inner.predicate()), null, null),
                        inner.aliases(), null);
            }
            if (trySymbol("(")) {
                var inner = or(depth + 1);
                symbol(")");
                return inner;
            }

            var aliases = new LinkedHashSet<Integer>();
            var left = operand(aliases);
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

        private Operand operand(Set<Integer> aliases) {
            if (peek().kind() == Kind.NAME) {
                var column = column();
                aliases.add(column.alias());
                return new Operand("column", column.alias(), column.column());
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
                if (matches.size() != 1 || matches.get(0).nodeId() != item.alias()
                        || !matches.get(0).columnName().equals(item.column()))
                    throw new Refused("sql.projection");
                var entity = metadata.getEntity(matches.get(0).entityId());
                var field = entity.effectiveFields().stream()
                        .filter(x -> x.id().equals(matches.get(0).fieldId())).findFirst().orElse(null);
                var column = field == null || field.column() == null ? null : entity.columns().stream()
                        .filter(x -> x.id().equals(field.column().columnId())).findFirst().orElse(null);
                if (column == null || !column.effectiveStorageName().equals(item.column())
                        || !normalize(entity.effectiveStorageName()).equals(find(item.alias()).object))
                    throw new Refused("sql.projection");
                outputs.add(new Output(item.name(), item.alias(), item.column()));
            }
            if (plan.pagination() != null && plan.pagination().cursorValues().stream()
                    .anyMatch(c -> selected.stream().noneMatch(x -> x.name().equals(c.resultName()))))
                throw new Refused("sql.projection");
            return outputs;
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
