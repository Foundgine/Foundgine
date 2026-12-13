package com.foundgine.federation.sync;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Stream;

/** Applies the generated migrations (codegen/output/<set>/sync/db/&lt;service&gt;/V*.sql) once, checksummed. */
public final class Migrator {
    private Migrator() {}

    public static final String HISTORY = "foundgine_schema_history";

    public static List<String> migrate(Connection connection, SyncPlan plan, String serviceId) {
        plan.service(serviceId);
        var directory = plan.generatedDirectory().resolve("db").resolve(serviceId);
        var applied = new ArrayList<String>();
        List<Path> scripts;
        try (Stream<Path> stream = Files.list(directory)) {
            scripts = stream.filter(p -> p.getFileName().toString().matches("V\\d+__.*\\.sql"))
                    .sorted(Comparator.comparingInt(p -> number(p.getFileName().toString()))).toList();
        } catch (IOException e) {
            throw new PlanException("cannot list " + directory + ": " + e.getMessage());
        }
        try (var unit = new Unit(connection)) {
            unit.exec("CREATE TABLE IF NOT EXISTS public." + HISTORY + " (script varchar(255) PRIMARY KEY, checksum char(64) NOT NULL, "
                    + "plan_fingerprint char(64) NOT NULL, applied_at timestamptz NOT NULL DEFAULT now())");
            var lock = new Sql.Args();
            unit.query("SELECT pg_advisory_xact_lock(hashtext(" + lock.add(HISTORY) + "))", lock);
            for (var script : scripts) {
                var name = script.getFileName().toString();
                String text;
                try { text = Files.readString(script, StandardCharsets.UTF_8); }
                catch (IOException e) { throw new PlanException("cannot read " + script + ": " + e.getMessage()); }
                var checksum = sha256(text);
                var select = new Sql.Args();
                var row = unit.one("SELECT checksum FROM public." + HISTORY + " WHERE script = " + select.add(name), select);
                if (row != null) {
                    if (!checksum.equals(String.valueOf(row[0]).strip()))
                        throw new IllegalStateException(serviceId + ": applied migration " + name
                                + " was changed (checksum mismatch); add a new V<n> migration instead");
                    continue;
                }
                unit.exec(text); // several statements in one script: the PostgreSQL driver runs them as one batch
                var insert = new Sql.Args();
                unit.exec("INSERT INTO public." + HISTORY + " (script, checksum, plan_fingerprint) VALUES (" + insert.add(name) + ", "
                        + insert.add(checksum) + ", " + insert.add(plan.fingerprint()) + ")", insert);
                applied.add(name);
            }
            unit.commit();
        }
        return applied;
    }

    private static int number(String fileName) { return Integer.parseInt(fileName.substring(1, fileName.indexOf("__"))); }

    private static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
