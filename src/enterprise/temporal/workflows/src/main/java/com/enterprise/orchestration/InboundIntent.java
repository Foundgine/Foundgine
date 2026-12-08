package com.enterprise.orchestration;

import java.util.List;
import java.util.Map;

/**
 * What a caller sends when it only knows what it wants from each domain (contracts/schemas/inbound-intent.v1.json):
 * no ordering and no bindings. {@link IntentComposer} derives both from the composition links. Read-only.
 */
public final class InboundIntent {
    private InboundIntent() {}

    /** @param where field to scalar, or list of scalars. Values are always literals. @param take null for the default. */
    public record Item(String id, String domain, String entity, List<String> select, Map<String, Object> where,
                       Integer take) {}

    /** tenantId is supplied by the authenticated host, never by a model. */
    public record Request(int schemaVersion, String tenantId, String correlationId, List<Item> intents) {}

    /** Either a plan or a rejection reason. vocabulary is the fingerprint of the contracts used. */
    public record Composition(OpenIntent.Plan plan, String vocabulary, String rejection) {}

    /** possiblyTruncated lists fragments that returned as many rows as they were allowed to. */
    public record Result(String status, List<String> order, Map<String, Object> results,
                         List<String> possiblyTruncated, String vocabulary) {}
}
