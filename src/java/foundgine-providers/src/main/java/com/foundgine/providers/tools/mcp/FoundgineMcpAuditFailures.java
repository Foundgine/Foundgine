package com.foundgine.providers.tools.mcp;

import java.util.concurrent.atomic.AtomicLong;

/** Makes audit sink failures visible without letting them affect the audited operation. */
final class FoundgineMcpAuditFailures {
    private static final System.Logger LOGGER = System.getLogger("com.foundgine.mcp.audit");
    private static final AtomicLong FAILURES = new AtomicLong();

    private FoundgineMcpAuditFailures() { }

    /** Some audited events are caller-triggered, so only the first and every hundredth failure are logged. */
    static void report(FoundgineMcpAuditEvent.Type type, RuntimeException failure) {
        long count = FAILURES.incrementAndGet();
        if (count != 1 && count % 100 != 0) return;
        try {
            // The exception type only: a sink's message may carry connection strings or event content.
            LOGGER.log(System.Logger.Level.ERROR, "Foundgine MCP audit sink failed (" + failure.getClass().getSimpleName()
                    + ") on " + type + "; " + count + " failure(s) so far.");
        } catch (RuntimeException ignored) { /* a broken logger must not affect the operation either */ }
    }
}
