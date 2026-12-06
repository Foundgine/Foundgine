package com.foundgine.runtime.recovery;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Cross-language conformance: the journal in src/conformance/mutation-ledger-journal.jsonl is the
 * {@code foundgine-mutation-ledger-v1} form every runtime must read and rewrite byte for byte. Set
 * {@code foundgine.conformance.dir} to override the default {@code ../../conformance}.
 */
class MutationLedgerConformanceTest {
    @TempDir Path dir;

    private static File fixture(String name) {
        String d = System.getProperty("foundgine.conformance.dir");
        return new File(d != null ? d : "../../conformance", name);
    }

    private static JsonNode scenarios() throws Exception {
        return new ObjectMapper().readTree(fixture("mutation-ledger-scenarios.json"));
    }

    private Path copyJournal() throws Exception {
        Path p = dir.resolve("journal.jsonl");
        Files.copy(fixture("mutation-ledger-journal.jsonl").toPath(), p);
        return p;
    }

    @Test
    void everyJournalLineRoundTripsByteForByte() throws Exception {
        List<String> lines = Files.readAllLines(fixture("mutation-ledger-journal.jsonl").toPath(), StandardCharsets.UTF_8);
        assertFalse(lines.isEmpty());
        for (String line : lines)
            assertEquals(line, MutationExecutionRecordJson.toJson(MutationExecutionRecordJson.fromJson(line)));
    }

    @Test
    void ledgerReadsTheJournalAndLatestVersionWins() throws Exception {
        var ledger = new FileMutationExecutionLedger(copyJournal().toString());
        JsonNode s = scenarios();
        for (JsonNode e : s.get("finalRecords")) {
            String tenant = e.get("tenant").isNull() ? null : e.get("tenant").asText();
            String subject = e.get("subject").isNull() ? null : e.get("subject").asText();
            var r = ledger.find(tenant, subject, e.get("idempotencyKey").asText()).orElseThrow();
            assertEquals(e.get("requestId").asText(), r.requestId());
            assertEquals(e.get("state").asText(), r.state().name());
            assertEquals(e.get("version").asLong(), r.version());
            assertEquals(e.get("resolution").isNull() ? null : e.get("resolution").asText(), r.resolution());
            assertEquals(e.get("affectedRows").size(), r.affectedRows().size());
        }
        var unresolved = ledger.listUnresolved(100).stream().map(MutationExecutionRecord::idempotencyKey).toList();
        var expected = new java.util.ArrayList<String>();
        s.get("unresolved").forEach(x -> expected.add(x.asText()));
        assertEquals(expected, unresolved);
    }

    @Test
    void idempotencyIdentityIsScopedBySemanticVersionAndContractFingerprint() throws Exception {
        var seed = MutationExecutionRecordJson.fromJson(Files.readAllLines(
                fixture("mutation-ledger-journal.jsonl").toPath(), StandardCharsets.UTF_8).get(0));
        var ledger = new InMemoryMutationExecutionLedger();
        var v1 = new MutationExecutionRecord(seed.tenant(), seed.subject(), "same-key", "request-v1",
                seed.planFingerprint(), seed.correlationId(), seed.state(), seed.attempt(), 0, seed.startedAt(),
                seed.updatedAt(), seed.leaseExpiresAt(), seed.receipt(), seed.affectedRows(), seed.auditAcknowledged(),
                seed.resolution(), "v1", "contract-a");
        var v1b = new MutationExecutionRecord(seed.tenant(), seed.subject(), "same-key", "request-v1b",
                seed.planFingerprint(), seed.correlationId(), seed.state(), seed.attempt(), 0, seed.startedAt(),
                seed.updatedAt(), seed.leaseExpiresAt(), seed.receipt(), seed.affectedRows(), seed.auditAcknowledged(),
                seed.resolution(), "v1", "contract-b");
        var v2 = new MutationExecutionRecord(seed.tenant(), seed.subject(), "same-key", "request-v2",
                seed.planFingerprint(), seed.correlationId(), seed.state(), seed.attempt(), 0, seed.startedAt(),
                seed.updatedAt(), seed.leaseExpiresAt(), seed.receipt(), seed.affectedRows(), seed.auditAcknowledged(),
                seed.resolution(), "v2", "contract-b");
        assertTrue(ledger.tryCreate(v1).created());
        assertTrue(ledger.tryCreate(v1b).created());
        assertTrue(ledger.tryCreate(v2).created());
        assertEquals("request-v1", ledger.find(seed.tenant(), seed.subject(), "same-key", "v1", "contract-a").orElseThrow().requestId());
        assertEquals("request-v1b", ledger.find(seed.tenant(), seed.subject(), "same-key", "v1", "contract-b").orElseThrow().requestId());
        assertEquals("request-v2", ledger.find(seed.tenant(), seed.subject(), "same-key", "v2", "contract-b").orElseThrow().requestId());
        assertTrue(ledger.find(seed.tenant(), seed.subject(), "same-key").isEmpty());
        var fileLedger = new FileMutationExecutionLedger(dir.resolve("scoped-ledger.jsonl").toString());
        assertTrue(fileLedger.tryCreate(v2).created());
        assertEquals("request-v2", fileLedger.find(seed.tenant(), seed.subject(), "same-key", "v2", "contract-b").orElseThrow().requestId());
        var roundTrip = MutationExecutionRecordJson.fromJson(MutationExecutionRecordJson.toJson(v2));
        assertEquals("v2", roundTrip.semanticVersion());
        assertEquals("contract-b", roundTrip.contractFingerprint());
        assertEquals(v2.identity(), roundTrip.identity());
        assertNotEquals(MutationExecutionRecord.identity("tenant\u001fsubject", "x", "key", "v1", "fp"),
                MutationExecutionRecord.identity("tenant", "subject\u001fx", "key", "v1", "fp"));
    }

    @Test
    void tornTailIsIgnoredAndCorruptLineFailsClosed() throws Exception {
        JsonNode s = scenarios();
        Path torn = copyJournal();
        Files.writeString(torn, s.get("tornTail").get("append").asText(), StandardCharsets.UTF_8, StandardOpenOption.APPEND);
        var ledger = new FileMutationExecutionLedger(torn.toString());
        assertEquals(s.get("finalRecords").size(), countFinal(ledger, s));

        Path corrupt = dir.resolve("corrupt.jsonl");
        List<String> lines = Files.readAllLines(fixture("mutation-ledger-journal.jsonl").toPath(), StandardCharsets.UTF_8);
        lines.set(s.get("corruptLine").get("replaceLine").asInt(), s.get("corruptLine").get("with").asText());
        Files.write(corrupt, lines, StandardCharsets.UTF_8);
        var bad = new FileMutationExecutionLedger(corrupt.toString());
        assertThrows(MutationLedgerException.class, () -> bad.find("t1", "s1", "k-started"));
    }

    private static int countFinal(FileMutationExecutionLedger ledger, JsonNode s) {
        int n = 0;
        for (JsonNode e : s.get("finalRecords")) {
            String tenant = e.get("tenant").isNull() ? null : e.get("tenant").asText();
            String subject = e.get("subject").isNull() ? null : e.get("subject").asText();
            if (ledger.find(tenant, subject, e.get("idempotencyKey").asText()).isPresent()) n++;
        }
        return n;
    }
}
