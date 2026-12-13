package com.foundgine.federation.sync;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Tenancy rules of the sync plane (codegen/output/<set>/sync/sync-plan.v1.json {@code tenancy}): every row, event and projection record belongs to
 * exactly one tenant, and the tenant is the first column of every key. Same rules as the Python and C# runtimes.
 */
public final class Tenancy {
    private Tenancy() {}

    /** Envelope schema version 2: {@code tenant} is a required envelope field. */
    public static final int ENVELOPE_VERSION = 2;
    /** The tenant of domains/&lt;d&gt;/data.yaml; data.&lt;tenant&gt;.yaml adds another tenant's rows. */
    public static final String DEFAULT_TENANT = "dev-tenant";
    public static final int MAX_LENGTH = 128;

    /** A non-empty printable string without surrounding whitespace, at most 128 characters. */
    public static String check(Object value) {
        if (!(value instanceof String s) || s.isEmpty() || !s.equals(s.strip())) throw invalid(value);
        int count = 0;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            count++;
            if (!printable(cp)) throw invalid(value);
        }
        if (count > MAX_LENGTH)
            throw new IllegalArgumentException("invalid tenant of " + count + " characters: expected 1-" + MAX_LENGTH
                    + " printable characters, no surrounding space");
        return s;
    }

    private static IllegalArgumentException invalid(Object value) {
        return new IllegalArgumentException("invalid tenant " + (value == null ? "null" : "'" + value + "'")
                + ": expected 1-" + MAX_LENGTH + " printable characters, no surrounding space");
    }

    private static boolean printable(int cp) {
        if (cp == ' ') return true;
        return switch (Character.getType(cp)) {
            case Character.CONTROL, Character.FORMAT, Character.SURROGATE, Character.PRIVATE_USE, Character.UNASSIGNED,
                 Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR, Character.SPACE_SEPARATOR -> false;
            default -> true;
        };
    }

    /** Kafka key of an event: {@code <tenant>:<aggregate id>}. */
    public static String messageKey(String tenant, String aggregate) { return check(tenant) + ":" + aggregate; }

    /**
     * data.yaml is tenant {@link #DEFAULT_TENANT}, data.&lt;tenant&gt;.yaml another tenant. An empty tenant name or a tenant given
     * twice is an error, never silently merged or ignored.
     */
    public static Map<String, Path> dataFiles(Path domainDirectory) {
        var files = new LinkedHashMap<String, Path>();
        var defaultFile = domainDirectory.resolve("data.yaml");
        if (Files.isRegularFile(defaultFile)) files.put(DEFAULT_TENANT, defaultFile);
        var others = new ArrayList<Path>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(domainDirectory, "data.*.yaml")) {
            for (var p : stream) others.add(p);
        } catch (IOException e) {
            throw new PlanException("cannot list " + domainDirectory + ": " + e.getMessage());
        }
        others.sort((a, b) -> a.getFileName().toString().compareTo(b.getFileName().toString()));
        for (var path : others) {
            var name = path.getFileName().toString();
            var tenant = name.substring("data.".length(), name.length() - ".yaml".length());
            if (tenant.isEmpty() || files.containsKey(tenant)) throw new PlanException("duplicate or empty tenant data file " + name);
            files.put(check(tenant), path);
        }
        return files;
    }
}
