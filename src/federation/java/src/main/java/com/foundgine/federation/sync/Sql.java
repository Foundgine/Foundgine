package com.foundgine.federation.sync;

import java.util.ArrayList;
import java.util.List;

/** SQL text helpers. */
public final class Sql {
    private Sql() {}

    /** Quotes an identifier. The plan only holds validated lowercase names (the generator checks them); quoting is defence in depth. */
    public static String q(String identifier) { return "\"" + identifier.replace("\"", "\"\"") + "\""; }

    public static String q(String schema, String table) { return q(schema) + "." + q(table); }

    /**
     * The positional parameters of one statement. {@link #add} returns the placeholder (optionally cast) to put in the SQL, so the
     * calls must happen in the order the placeholders appear in the text.
     */
    public static final class Args {
        private final List<Object> values = new ArrayList<>();

        public String add(Object value) { return add(value, null); }

        public String add(Object value, String cast) {
            values.add(value);
            return cast == null ? "?" : "CAST(? AS " + cast + ")";
        }

        public List<Object> values() { return values; }
    }
}
