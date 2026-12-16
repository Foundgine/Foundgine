package com.foundgine.benchmarks.highassurance.postgres;

import com.foundgine.benchmarks.highassurance.TransferFunds;
import highassurancebanking.generated.evidence.TransferFundsRequest;
import highassurancebanking.generated.evidence.TransferFundsResult;
import highassurancebanking.generated.services.TransferFundsHandler;

import java.sql.SQLException;
import java.time.Instant;
import java.util.*;

/** Application-facing boundary for the PostgreSQL high-assurance TransferFunds executor. */
public final class PostgresTransferFundsService implements TransferFundsHandler {
    public record Receipt(
            UUID transferId,
            UUID sourceAccountId,
            UUID destinationAccountId,
            java.math.BigDecimal amount,
            boolean replay,
            Instant committedAt,
            long authorizationVersion,
            String authorizationFingerprint) {}

    private final PostgresTransferFundsExecutor executor;

    public PostgresTransferFundsService(PostgresTransferFundsExecutor executor) {
        this.executor = Objects.requireNonNull(executor);
    }

    /** The YAML-declared service boundary. The rules stay in {@link #execute}. */
    @Override
    public TransferFundsResult handle(String subject, String tenantId, TransferFundsRequest input) throws SQLException {
        var receipt = execute(UUID.fromString(subject), Integer.parseInt(tenantId), new TransferFunds.Command(
                input.sourceAccountId(), input.destinationAccountId(), input.amount(), input.idempotencyKey()));
        return new TransferFundsResult(receipt.transferId(), receipt.replay());
    }

    public Receipt execute(UUID actorId, int tenantId, TransferFunds.Command command)
            throws SQLException {
        var r = executor.execute(actorId, tenantId, command);
        return new Receipt(
                r.transferId(),
                command.sourceAccountId(),
                command.destinationAccountId(),
                command.amount(),
                r.replay(),
                Instant.now(),
                r.authorizationVersion(),
                r.authorizationFingerprint());
    }
}
