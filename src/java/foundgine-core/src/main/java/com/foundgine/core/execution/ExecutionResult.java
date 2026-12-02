package com.foundgine.core.execution;

import java.util.List;

public record ExecutionResult(
        List<ExecutionRow> rows,
        ExecutionPageInfo pageInfo,
        ExecutionEvidence evidence,
        ExecutionReceipt receipt,
        ResultCacheInfo cache) {
    public ExecutionResult(List<ExecutionRow> rows) { this(rows, null, null, null, null); }
    public ExecutionResult(List<ExecutionRow> rows, ExecutionPageInfo pageInfo,
            ExecutionEvidence evidence, ExecutionReceipt receipt) {
        this(rows, pageInfo, evidence, receipt, null);
    }
}
