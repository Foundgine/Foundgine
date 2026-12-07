package com.foundgine.providers.storage.postgresvector;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

import javax.sql.DataSource;

/**
 * <p>There is no test for an undefined distance value: {@code PgVectorDistance} is a real Java {@code enum}, and
 * {@code DistanceOperator}, {@code ToScore} and {@code VectorOpsClass} are exhaustive {@code switch} expressions
 * over it, so an "undefined" distance cannot be constructed through normal code and no guard clause is reachable.
 */
class PgVectorNullGuardParityTest {

    private static final PgVectorSemanticLexicalCandidateSource.EmbeddingGenerator GENERATOR =
            token -> new float[] {1f};

    @Test
    void retrieveThrowsWhenRequestIsNull() {
        var source = new PgVectorSemanticLexicalCandidateSource(new DummyDataSource(), GENERATOR);

        assertThrows(NullPointerException.class, () -> source.retrieve(null));
    }

    @Test
    void indexContractThrowsWhenContractIsNull() {
        var client = new PgVectorSemanticLexiconIndexClient(new DummyDataSource(), GENERATOR);

        assertThrows(NullPointerException.class, () -> client.indexContract(null));
    }

    @Test
    void indexEntryThrowsWhenEntryIsNull() {
        var client = new PgVectorSemanticLexiconIndexClient(new DummyDataSource(), GENERATOR);

        assertThrows(NullPointerException.class, () -> client.indexEntry(null));
    }

    /** Minimal no-op DataSource — construction never opens a real connection. */
    private static final class DummyDataSource implements DataSource {
        public java.sql.Connection getConnection() {
            throw new UnsupportedOperationException();
        }

        public java.sql.Connection getConnection(String u, String p) {
            throw new UnsupportedOperationException();
        }

        public <T> T unwrap(Class<T> c) {
            throw new UnsupportedOperationException();
        }

        public boolean isWrapperFor(Class<?> c) {
            return false;
        }

        public java.io.PrintWriter getLogWriter() {
            return null;
        }

        public void setLogWriter(java.io.PrintWriter w) {}

        public void setLoginTimeout(int s) {}

        public int getLoginTimeout() {
            return 0;
        }

        public java.util.logging.Logger getParentLogger() {
            return java.util.logging.Logger.getGlobal();
        }
    }
}
