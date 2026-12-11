package com.foundgine.temporal.worker;

/**
 * Application-owned start boundary for the operator CLI. Implementations resolve tenant and
 * initiator from trusted host identity and select the process definition from a server-side
 * {@code FoundgineProcessCatalog}; callers provide only a process name and business payload.
 */
public interface FoundgineTemporalCliProcessStarter {
    /** Starts the named catalog process and returns its workflow id. */
    String start(String process, String businessKey, String payloadJson, String correlationId);
}
