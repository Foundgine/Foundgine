package com.foundgine.providers.storage.sql;

/**
 * Opt-in behaviour switches for {@link SqlCompiler}. The defaults preserve the original output.
 *
 * <p>When {@code optionalChildRelationships} is true, child relationships are LEFT JOINs so a
 * parent without children still produces a row (NULL child columns, which the result materializer
 * skips). A child's authorization predicate is then written into that child's own ON clause instead
 * of WHERE; in WHERE it would turn the LEFT JOIN back into an inner join. The root predicate stays
 * in WHERE. Cursor-paginated ordering by a child-relationship field can now meet NULLs, which the
 * cursor codec rejects; leave this off for that combination.
 */
public record SqlCompilerOptions(boolean optionalChildRelationships) {
    public static final SqlCompilerOptions DEFAULT = new SqlCompilerOptions(false);
}
