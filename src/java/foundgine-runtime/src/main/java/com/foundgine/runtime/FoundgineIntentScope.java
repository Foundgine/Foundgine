package com.foundgine.runtime;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Everything a domain API hook can see about one intent. */
public final class FoundgineIntentScope<TPrincipal> {
    private final FoundgineIntentRequest request;
    private final FoundgineMutationIntentRequest mutation;
    private final TPrincipal caller;
    private final String correlationId;
    private final Map<String, Object> items = new ConcurrentHashMap<>();
    private volatile Throwable failure;

    FoundgineIntentScope(FoundgineIntentRequest request, FoundgineMutationIntentRequest mutation,
            TPrincipal caller, String correlationId) {
        this.request = request;
        this.mutation = mutation;
        this.caller = caller;
        this.correlationId = correlationId;
    }

    /** The read, explain or capabilities command; null for mutations. */
    public FoundgineIntentRequest request() { return request; }

    /** The mutation command; null otherwise. */
    public FoundgineMutationIntentRequest mutation() { return mutation; }

    public TPrincipal caller() { return caller; }

    public String correlationId() { return correlationId; }

    /** Per-intent state shared between the before and after methods. Null keys and values are not allowed. */
    public Map<String, Object> items() { return items; }

    /** Set for the after method when the intent threw instead of returning a result. */
    public Throwable failure() { return failure; }

    public boolean isMutation() { return mutation != null; }

    void failure(Throwable value) { failure = value; }
}
