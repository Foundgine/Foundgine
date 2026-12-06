package com.foundgine.runtime.recovery;

import java.util.List;
import java.util.Objects;

/**
 * Decides which mutation engine reconciles which unresolved execution. A record must only be reconciled by the engine
 * (provider, reconciler, authorization) of the model version that wrote it: asking another version's provider whether
 * the mutation was applied can answer "not applied" for a mutation that was, and the key would then be retried.
 */
public interface MutationRecoveryRouter {
    /** Unresolved executions of every version sharing the ledger, oldest first. */
    List<MutationExecutionRecord> listUnresolved(int limit);

    /** The engine for this record, or null when none may reconcile it (unknown, retired or changed version). The caller closes the route. */
    Route route(MutationExecutionRecord record);

    /** The engine that may reconcile one record, plus whatever must stay held while it does (for example a version lease). */
    final class Route implements AutoCloseable {
        private final MutationRecovery recovery;
        private AutoCloseable scope;

        public Route(MutationRecovery recovery, AutoCloseable scope) {
            this.recovery = Objects.requireNonNull(recovery, "recovery");
            this.scope = scope;
        }

        public MutationRecovery recovery() { return recovery; }

        @Override public synchronized void close() {
            AutoCloseable s = scope;
            scope = null;
            if (s == null) return;
            try { s.close(); } catch (RuntimeException e) { throw e; } catch (Exception e) { throw new IllegalStateException(e); }
        }
    }

    /** The host-level case: one engine reconciles everything in its ledger. */
    static MutationRecoveryRouter single(MutationRecovery recovery) {
        Objects.requireNonNull(recovery, "recovery");
        return new MutationRecoveryRouter() {
            @Override public List<MutationExecutionRecord> listUnresolved(int limit) { return recovery.listUnresolved(limit); }
            @Override public Route route(MutationExecutionRecord record) { return new Route(recovery, null); }
        };
    }
}
