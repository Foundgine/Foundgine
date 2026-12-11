package com.foundgine.federation;

import com.foundgine.workflow.Json;
import com.foundgine.runtime.configuration.FoundgineYamlConfigurationCompiler;
import com.foundgine.runtime.configuration.FoundgineYamlSemanticModelCompiler;
import com.foundgine.runtime.configuration.FoundgineYamlIntegrationCompiler;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * Commands:
 *   conformance <definitions> [--summary <file>]       run scenarios.yaml in-process; exit 1 on any failure
 *   ask <definitions> --caller <name> [--as-of <date>] [--unavailable a,b] <intent>
 */
public final class FederationCli {
    private FederationCli() {}

    public static void main(String[] args) throws Exception {
        if (args.length < 2) { usage(); System.exit(2); }
        var federation = Definitions.load(Path.of(args[1]));
        var runtimeCompilation = FoundgineYamlConfigurationCompiler.compileFile(
                Path.of(args[1]).resolve("customer360.yaml").toAbsolutePath().normalize());
        var runtimeModel = FoundgineYamlSemanticModelCompiler.compile(runtimeCompilation, Map.of());
        FoundgineYamlIntegrationCompiler.compileMetadata(runtimeCompilation, Map.of());
        System.out.println("Foundgine.Runtime model: " + runtimeModel.entities().size()
                + " entities; fingerprint " + runtimeCompilation.fingerprint());
        switch (args[0]) {
            case "conformance" -> System.exit(conformance(federation, option(args, "--summary")));
            case "ask" -> {
                var caller = federation.callerByName(required(args, "--caller"));
                if (caller == null) throw new IllegalArgumentException("unknown caller");
                var asOf = option(args, "--as-of") == null ? java.time.LocalDate.now().toString() : option(args, "--as-of");
                var unavailable = option(args, "--unavailable") == null ? List.<String>of() : List.of(option(args, "--unavailable").split(","));
                var outcome = inProcess(federation, unavailable).ask("customer-health", args[args.length - 1], caller.token(), asOf);
                System.out.println(Json.canonical(toJson(outcome)));
            }
            default -> { usage(); System.exit(2); }
        }
    }

    public static Orchestrator inProcess(Definitions.Federation federation, List<String> unavailable) {
        var endpoints = new ArrayList<DomainEndpoint>();
        for (var d : federation.domains())
            if (!unavailable.contains(d.name())) endpoints.add(DomainEndpoint.inProcess(new MemoryDomain(d), federation));
        return new Orchestrator(federation, endpoints);
    }

    @SuppressWarnings("unchecked")
    static int conformance(Definitions.Federation federation, String summaryPath) throws Exception {
        var doc = (Map<String, Object>) Yaml.parse(Files.readString(federation.root().resolve("scenarios.yaml"), StandardCharsets.UTF_8));
        var asOf = (String) doc.get("asOf");
        int failures = 0;
        var summary = new ArrayList<String>();
        for (var raw : (List<Object>) doc.get("scenarios")) {
            var s = (Map<String, Object>) raw;
            var id = (String) s.get("id");
            var expect = (Map<String, Object>) s.get("expect");
            var unavailable = s.get("unavailable") == null ? List.<String>of() : (List<String>) s.get("unavailable");
            var caller = federation.callerByName((String) s.get("caller"));
            var outcome = inProcess(federation, unavailable).ask("customer-health", (String) s.get("intent"), caller.token(), asOf);
            var problems = new ArrayList<String>();
            check(problems, "status", expect.get("status"), outcome.status());
            if (expect.containsKey("domains")) check(problems, "domains", expect.get("domains"), outcome.domains());
            if (expect.containsKey("identities"))
                check(problems, "identities", expect.get("identities"), outcome.rows().stream().map(r -> (String) r.get("CustomerNumber")).toList());
            if (expect.containsKey("options"))
                check(problems, "options", new TreeSet<>((List<String>) expect.get("options")).stream().toList(), options(outcome));
            System.out.println((problems.isEmpty() ? "PASS " : "FAIL ") + id + " -> " + outcome.status() + " " + outcome.domains()
                    + (problems.isEmpty() ? "" : " " + problems) + " :: " + outcome.message());
            if (!problems.isEmpty()) failures++;
            summary.add(summarize(id, outcome));
        }
        if (summaryPath != null) Files.writeString(Path.of(summaryPath), String.join("\n", summary) + "\n", StandardCharsets.UTF_8);
        System.out.println(failures == 0 ? "All scenarios passed." : failures + " scenario(s) failed.");
        return failures == 0 ? 0 : 1;
    }

    static List<String> options(Orchestrator.Outcome o) {
        var set = new TreeSet<String>();
        if (o.plan() != null) o.plan().clarifications().forEach(c -> c.options().forEach(x -> set.add(x.domain() + "." + x.capability())));
        return List.copyOf(set);
    }

    /** Language-neutral one-line summary; the C# runner writes the same text for the same outcome. */
    @SuppressWarnings("unchecked")
    static String summarize(String id, Orchestrator.Outcome o) {
        var rows = new ArrayList<String>();
        for (var row : o.rows()) {
            var cells = new ArrayList<String>();
            row.forEach((k, v) -> cells.add(k + "=" + (v instanceof List<?> l ? String.join("/", (List<String>) l) : v)));
            rows.add(String.join(";", cells));
        }
        var steps = o.plan() == null ? List.<String>of() : o.plan().steps().stream().map(s -> s.id() + ":" + s.domain() + "." + s.capability()).toList();
        return id + "|" + o.status() + "|" + String.join(",", steps) + "|" + String.join(",", options(o)) + "|" + String.join(" || ", rows);
    }

    static void check(List<String> problems, String what, Object expected, Object actual) {
        if (!String.valueOf(expected).equals(String.valueOf(actual))) problems.add(what + ": expected " + expected + " but was " + actual);
    }

    static Map<String, Object> toJson(Orchestrator.Outcome o) {
        var json = new LinkedHashMap<String, Object>();
        json.put("status", o.status());
        json.put("message", o.message());
        json.put("diagnostics", o.diagnostics());
        if (o.plan() != null) {
            json.put("intentFingerprint", o.plan().intentFingerprint());
            var steps = new ArrayList<Object>();
            for (var s : o.plan().steps()) {
                var m = new LinkedHashMap<String, Object>();
                m.put("id", s.id()); m.put("domain", s.domain()); m.put("capability", s.capability()); m.put("version", s.version());
                m.put("requirement", s.requirement()); m.put("dependsOn", s.dependsOn()); m.put("requiredClaims", s.requiredClaims());
                m.put("metadataFingerprint", s.metadataFingerprint());
                steps.add(m);
            }
            json.put("steps", steps);
            var clarifications = new ArrayList<Object>();
            for (var c : o.plan().clarifications()) {
                var m = new LinkedHashMap<String, Object>();
                m.put("requirement", c.text());
                m.put("options", c.options().stream().map(x -> {
                    var option = new LinkedHashMap<String, Object>(); // Map.of rejects the null description of an undocumented capability
                    option.put("domain", x.domain()); option.put("capability", x.capability()); option.put("description", x.description());
                    return option;
                }).toList());
                clarifications.add(m);
            }
            json.put("clarifications", clarifications);
        }
        json.put("rows", o.rows());
        return json;
    }

    static String option(String[] args, String name) {
        for (int i = 0; i < args.length - 1; i++) if (args[i].equals(name)) return args[i + 1];
        return null;
    }
    static String required(String[] args, String name) {
        var v = option(args, name);
        if (v == null) throw new IllegalArgumentException(name + " is required");
        return v;
    }
    static void usage() {
        System.err.println("usage: conformance <definitions> [--summary file] | ask <definitions> --caller <name> [--as-of date] [--unavailable a,b] <intent>");
    }
}
