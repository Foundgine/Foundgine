package com.foundgine.workflow;

import com.foundgine.workflow.Metadata.WorkflowDomainMetadata;
import com.foundgine.workflow.Metadata.WorkflowEntity;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * Compares one domain as the Java adapter reads it (the published vocabulary) with the same domain as the C# compiler
 * produced it (a generated {@code *.workflow-model.v1.json}). Only what planning and stitching depend on is compared:
 * the domain's task queue and tenant field, and for each entity its readability, key, readable fields and internal
 * fields, and its relationships (name, target, join fields and cardinality), all as sets; order is not meaningful. The model
 * digest hashes the whole model, so a relationship declared only in the YAML and missing from the compiled model makes the
 * Java and C# stitch-evidence logs differ even though planning would not notice. Aliases and scopes are out of scope because
 * the vocabulary format does not carry them in the same shape.
 *
 * <p>{@code DriftCheck <domain> <vocabulary.json> <workflow-model.json>}: prints "no drift" and exits 0, or one line per
 * difference and exits 1.
 */
public final class DriftCheck {
    private DriftCheck() {}

    public static void main(String[] args) throws Exception {
        if (args.length != 3) {
            System.err.println("usage: DriftCheck <domain> <vocabulary.json> <workflow-model.json>");
            System.exit(2);
        }
        WorkflowDomainMetadata fromVocabulary;
        WorkflowDomainMetadata compiled;
        try {
            fromVocabulary = VocabularyContract.read(Files.readString(Path.of(args[1])), args[0]);
            compiled = WorkflowModelJson.read(Files.readString(Path.of(args[2]))).domain(args[0]);
        } catch (StitchingException e) {
            System.out.println("DRIFT " + args[0] + ": cannot compare, a document does not read: " + e.getMessage().replace("\n", " "));
            System.exit(1);
            return;
        }
        var differences = compare(fromVocabulary, compiled);
        if (differences.isEmpty()) {
            System.out.println("DRIFT " + args[0] + ": no drift between " + Path.of(args[1]).getFileName() + " and " + Path.of(args[2]).getFileName());
            return;
        }
        for (var d : differences) System.out.println("DRIFT " + args[0] + ": " + d);
        System.exit(1);
    }

    /** Differences between the vocabulary reading and the compiled metadata, in a stable order. Empty when they agree. */
    public static List<String> compare(WorkflowDomainMetadata vocabulary, WorkflowDomainMetadata compiled) {
        var out = new ArrayList<String>();
        if (!vocabulary.taskQueue().equals(compiled.taskQueue()))
            out.add("task queue: vocabulary '" + vocabulary.taskQueue() + "', compiled '" + compiled.taskQueue() + "'");
        if (!vocabulary.tenantField().equals(compiled.tenantField()))
            out.add("tenant field: vocabulary '" + vocabulary.tenantField() + "', compiled '" + compiled.tenantField() + "'");

        var v = byName(vocabulary);
        var c = byName(compiled);
        for (var name : new TreeSet<>(c.keySet()))
            if (!v.containsKey(name)) out.add("entity " + name + ": compiled, not in the vocabulary");
        for (var name : new TreeSet<>(v.keySet())) {
            var a = v.get(name);
            var b = c.get(name);
            if (b == null) continue;
            if (a.readable() != b.readable()) out.add("entity " + name + ": readable vocabulary " + a.readable() + ", compiled " + b.readable());
            if (!a.key().equals(b.key())) out.add("entity " + name + ": key vocabulary '" + a.key() + "', compiled '" + b.key() + "'");
            setDifference(out, name, "fields", a.fields(), b.fields());
            setDifference(out, name, "internal fields", a.internalFields(), b.internalFields());
            setDifference(out, name, "relationships", relationships(a), relationships(b));
        }
        return out;
    }

    private static Map<String, WorkflowEntity> byName(WorkflowDomainMetadata d) {
        var m = new LinkedHashMap<String, WorkflowEntity>();
        for (var e : d.entities()) m.put(e.name(), e);
        return m;
    }

    private static List<String> relationships(WorkflowEntity e) {
        var out = new ArrayList<String>();
        for (var r : e.relationships())
            out.add(r.name() + " -> " + r.target() + " (" + r.sourceField() + " = " + r.targetField() + ", " + r.cardinality() + ")");
        return out;
    }

    private static void setDifference(List<String> out, String entity, String what, List<String> vocabulary, List<String> compiled) {
        var onlyVocabulary = new TreeSet<>(vocabulary);
        onlyVocabulary.removeAll(compiled);
        var onlyCompiled = new TreeSet<>(compiled);
        onlyCompiled.removeAll(vocabulary);
        if (!onlyVocabulary.isEmpty()) out.add("entity " + entity + ": " + what + " only in the vocabulary: " + onlyVocabulary);
        if (!onlyCompiled.isEmpty()) out.add("entity " + entity + ": " + what + " only compiled: " + onlyCompiled);
    }
}
