package com.foundgine.providers.storage.inmemory;

import static com.foundgine.core.execution.AccessConformance.*;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.foundgine.core.execution.*;
import com.foundgine.core.execution.MutationConformance.Assignment;
import com.foundgine.core.execution.MutationConformance.Step;

import java.util.*;

/**
 * A test-only document-store adapter: it proves the contract does not take a SQL shape. It accepts a closed set of
 * stages, operators and keys; anything else is unprovable.
 */
final class DocumentAccessInspector implements MutationConformance.WriteInspector {
    record DocumentArtifact(String text) {}

    // Duplicate keys are refused rather than silently collapsed.
    private static final ObjectMapper JSON =
            new ObjectMapper().enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION);

    @Override
    public String dialect() {
        return "document-test";
    }

    @Override
    public ArtifactDigest digest(Object artifact) {
        return new ArtifactDigest(((DocumentArtifact) artifact).text(), "");
    }

    @Override
    public AccessConformance.Inspection inspect(Object artifact) {
        try {
            return new AccessConformance.Inspection(new Reader().read(parse(artifact)), null);
        } catch (Unknown e) {
            return AccessConformance.Inspection.unprovable(e.getMessage());
        }
    }

    @Override
    public MutationConformance.Inspection inspectWrite(Object artifact) {
        try {
            return new MutationConformance.Inspection(new Reader().write(parse(artifact)), null);
        } catch (Unknown e) {
            return new MutationConformance.Inspection(null, e.getMessage());
        }
    }

    private static JsonNode parse(Object artifact) {
        try {
            return JSON.readTree(((DocumentArtifact) artifact).text());
        } catch (java.io.IOException e) {
            throw new Unknown("document.json");
        }
    }

    private static final class Unknown extends RuntimeException {
        Unknown(String reason) {
            super(reason);
        }
    }

    private static final class Reader {
        private final List<Scope> scopes = new ArrayList<>();
        private final Map<String, Integer> aliases = new HashMap<>();
        private final List<String> objects = new ArrayList<>();
        private final List<String> functions = new ArrayList<>();
        private final List<Output> outputs = new ArrayList<>();
        private boolean projected;
        private com.foundgine.core.execution.AccessConformance.Operand limit;
        private com.foundgine.core.execution.AccessConformance.Operand offset;

        Description read(JsonNode root) {
            var top = keys(root, List.of("aggregate", "node", "pipeline"), List.of());
            var node = number(top.get("node"));
            aliases.put("", node);
            pipeline(top.get("pipeline"), node, "", null, text(top.get("aggregate")), Join.ROOT, null, null);
            if (!projected) throw new Unknown("document.no-projection");
            return new Description("read", objects.stream().distinct().toList(), functions, scopes, outputs, limit, offset);
        }

        private void pipeline(JsonNode pipeline, int node, String path, Integer parent, String collection,
                Join join, String local, String foreign) {
            objects.add(collection);
            var matches = new ArrayList<Predicate>();
            var ordered = new ArrayList<com.foundgine.core.execution.AccessConformance.Order>();
            if (!pipeline.isArray()) throw new Unknown("document.shape");
            for (int i = 0; i < pipeline.size(); i++) {
                if (projected) throw new Unknown("document.stage-after-projection");
                var stage = single(pipeline.get(i));
                var body = stage.getValue();
                switch (stage.getKey()) {
                    case "$match" -> {
                        var match = predicate(body, node);
                        if (match != null) matches.add(match);
                    }
                    case "$sort" -> {
                        if (limit != null || offset != null) throw new Unknown("document.paging");
                        body.fieldNames().forEachRemaining(x -> {
                            var direction = number(body.get(x));
                            if (direction != 1 && direction != -1) throw new Unknown("document.sort");
                            ordered.add(new com.foundgine.core.execution.AccessConformance.Order(
                                    field(x), direction == -1));
                        });
                    }
                    case "$limit", "$skip" -> {
                        boolean isLimit = stage.getKey().equals("$limit");
                        if (parent != null || limit != null || (!isLimit && offset != null))
                            throw new Unknown("document.paging");
                        var page = new com.foundgine.core.execution.AccessConformance.Operand(
                                "value", 0, com.foundgine.core.execution.AccessConformance.encodeValue(number(body)));
                        if (isLimit) limit = page;
                        else offset = page;
                    }
                    case "$lookup" -> {
                        if (limit != null || offset != null) throw new Unknown("document.paging");
                        var lookup = keys(body,
                                List.of("from", "localField", "foreignField", "as", "pipeline"), List.of());
                        if (++i == pipeline.size()) throw new Unknown("document.lookup-without-unwind");
                        var next = single(pipeline.get(i));
                        if (!next.getKey().equals("$unwind"))
                            throw new Unknown("document.lookup-without-unwind");
                        var unwind = keys(next.getValue(),
                                List.of("path", "preserveNullAndEmptyArrays"), List.of());
                        var alias = field(text(lookup.get("as")));
                        if (!text(unwind.get("path")).equals("$" + alias) || !alias.matches("n[0-9]{1,6}"))
                            throw new Unknown("document.alias");
                        var child = Integer.parseInt(alias.substring(1));
                        var childPath = path + alias + ".";
                        aliases.put(childPath, child);
                        pipeline(lookup.get("pipeline"), child, childPath, node, text(lookup.get("from")),
                                unwind.get("preserveNullAndEmptyArrays").asBoolean() ? Join.LEFT_OUTER : Join.INNER,
                                field(text(lookup.get("localField"))), field(text(lookup.get("foreignField"))));
                    }
                    case "$project" -> {
                        if (parent != null) throw new Unknown("document.stage");
                        project(body);
                    }
                    default -> throw new Unknown("document.stage");
                }
            }
            scopes.add(new Scope(node, parent, collection, join, local, foreign, and(matches), ordered));
        }

        private void project(JsonNode body) {
            var excluded = false;
            for (var item : (Iterable<Map.Entry<String, JsonNode>>) body::fields) {
                if (item.getKey().equals("_id") && item.getValue().isInt() && item.getValue().asInt() == 0) {
                    excluded = true;
                    continue;
                }
                var source = text(item.getValue());
                if (!source.startsWith("$")) throw new Unknown("document.projection");
                var cut = source.lastIndexOf('.') + 1;
                var node = aliases.get(cut == 0 ? "" : source.substring(1, cut));
                if (node == null) throw new Unknown("document.projection");
                outputs.add(new Output(item.getKey(), node, field(source.substring(cut == 0 ? 1 : cut))));
            }
            // Without this the store returns the id whether or not it was asked for.
            if (!excluded) throw new Unknown("document.implicit-id");
            projected = true;
        }

        MutationConformance.Description write(JsonNode root) {
            var top = keys(root, List.of("transaction", "operations"), List.of());
            var steps = new ArrayList<Step>();
            for (int i = 0; i < top.get("operations").size(); i++) steps.add(step(top.get("operations").get(i), i));
            return new MutationConformance.Description(top.get("transaction").asBoolean(),
                    steps.stream().map(Step::object).distinct().toList(), functions, steps);
        }

        private Step step(JsonNode op, int i) {
            String verb;
            String kind;
            List<String> required;
            List<String> optional;
            if (op.has("insertOne")) {
                verb = "insertOne";
                kind = "create";
                required = List.of("document");
                optional = List.of("validator", "returning");
            } else if (op.has("updateMany")) {
                verb = "updateMany";
                kind = "update";
                required = List.of("update");
                optional = List.of("filter", "validator", "returning");
            } else if (op.has("deleteMany")) {
                verb = "deleteMany";
                kind = "delete";
                required = List.of();
                optional = List.of("filter", "returning");
            } else if (op.has("upsertOne")) {
                verb = "upsertOne";
                kind = "upsert";
                required = List.of("key", "insert", "onMatch");
                optional = List.of("onMatchFilter", "validator", "returning");
            } else {
                throw new Unknown("document.operation");
            }
            var all = new ArrayList<>(required);
            all.add(verb);
            var keys = keys(op, all, optional);

            var assignments = switch (kind) {
                case "create" -> assignments(keys.get("document"));
                case "update" -> assignments(set(keys.get("update")));
                case "upsert" -> assignments(keys.get("insert"));
                default -> List.<Assignment>of();
            };
            var onMatch = kind.equals("upsert") ? assignments(set(keys.get("onMatch"))) : List.<Assignment>of();
            var filter = kind.equals("upsert") ? "onMatchFilter" : "filter";

            return new Step(kind, text(keys.get(verb)), assignments, onMatch,
                    keys.containsKey(filter) ? predicate(keys.get(filter), i) : null,
                    keys.containsKey("validator") ? predicate(keys.get("validator"), i) : null,
                    keys.containsKey("key") ? fields(keys.get("key")) : List.of(),
                    keys.containsKey("returning") ? fields(keys.get("returning")) : List.of());
        }

        private static JsonNode set(JsonNode update) {
            return keys(update, List.of("$set"), List.of()).get("$set");
        }

        private static List<String> fields(JsonNode array) {
            var values = new ArrayList<String>();
            array.forEach(x -> values.add(field(text(x))));
            return values;
        }

        private static List<Assignment> assignments(JsonNode document) {
            var values = new ArrayList<Assignment>();
            for (var item : (Iterable<Map.Entry<String, JsonNode>>) document::fields) {
                var v = item.getValue();
                Operand operand;
                if (v.isObject()) {
                    var result = keys(v, List.of("$result"), List.of()).get("$result");
                    operand = new Operand("result", number(result.get(0)), field(text(result.get(1))));
                } else {
                    operand = new Operand("value", 0, encodeValue(scalar(v)));
                }
                values.add(new Assignment(field(item.getKey()), operand));
            }
            return values;
        }

        private Predicate predicate(JsonNode expression, int node) {
            var entry = single(expression);
            var name = entry.getKey();
            var body = entry.getValue();
            if (name.equals("$where") || name.equals("$expr") || name.equals("$function")) {
                functions.add(name);
                return null;
            }
            if (name.equals("$and") || name.equals("$or")) {
                var parts = new ArrayList<Predicate>();
                for (var item : body) {
                    var part = predicate(item, node);
                    if (part == null) throw new Unknown("document.group");
                    parts.add(part);
                }
                if (parts.isEmpty()) throw new Unknown("document.group");
                return new Predicate(name.substring(1), parts, null, null);
            }

            var column = new Operand("column", node, field(name));
            var test = single(body);
            var value = test.getValue();
            switch (test.getKey()) {
                case "$eq", "$gt", "$gte", "$lt", "$lte" -> {
                    return new Predicate(test.getKey().substring(1), List.of(), column, operand(value));
                }
                case "$in" -> {
                    var items = new ArrayList<>();
                    for (var item : value) {
                        if (item.isNull()) throw new Unknown("document.in-null");
                        items.add(scalar(item));
                    }
                    return new Predicate("in", List.of(), column, new Operand("value", 0, encodeValue(items)));
                }
                // "Present and different". $ne alone also matches a missing field, which SQL-like <> does not.
                case "$nin" -> {
                    if (value.size() != 2 || !value.get(1).isNull()) throw new Unknown("document.operator");
                    return new Predicate("neq", List.of(), column, operand(value.get(0)));
                }
                default -> throw new Unknown("document.operator");
            }
        }

        private static Operand operand(JsonNode value) {
            return value.isObject()
                    ? new Operand("context", 0, text(keys(value, List.of("$context"), List.of()).get("$context")))
                    : new Operand("value", 0, encodeValue(scalar(value)));
        }

        private static Object scalar(JsonNode value) {
            if (value.isTextual()) return value.asText();
            if (value.isIntegralNumber() && value.canConvertToLong()) return value.asLong();
            if (value.isBoolean()) return value.asBoolean();
            if (value.isNull()) return null;
            throw new Unknown("document.value");
        }

        private static Predicate and(List<Predicate> parts) {
            if (parts.isEmpty()) return null;
            return parts.size() == 1 ? parts.get(0) : new Predicate("and", parts, null, null);
        }

        private static int number(JsonNode value) {
            if (value == null || !value.isInt()) throw new Unknown("document.number");
            return value.asInt();
        }

        private static String text(JsonNode value) {
            if (value == null || !value.isTextual()) throw new Unknown("document.text");
            return value.asText();
        }

        private static String field(String name) {
            if (name.isEmpty() || name.contains(".") || name.startsWith("$")) throw new Unknown("document.field");
            return name;
        }

        private static Map.Entry<String, JsonNode> single(JsonNode e) {
            if (!e.isObject() || e.size() != 1) throw new Unknown("document.shape");
            return e.fields().next();
        }

        // Exactly these keys.
        private static Map<String, JsonNode> keys(JsonNode e, List<String> required, List<String> optional) {
            if (!e.isObject()) throw new Unknown("document.shape");
            var result = new HashMap<String, JsonNode>();
            for (var item : (Iterable<Map.Entry<String, JsonNode>>) e::fields) {
                if (!required.contains(item.getKey()) && !optional.contains(item.getKey()))
                    throw new Unknown("document.key");
                result.put(item.getKey(), item.getValue());
            }
            if (!result.keySet().containsAll(required)) throw new Unknown("document.key");
            return result;
        }
    }
}
