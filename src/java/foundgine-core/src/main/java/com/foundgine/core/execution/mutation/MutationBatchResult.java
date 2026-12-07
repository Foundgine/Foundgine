package com.foundgine.core.execution.mutation;

import java.util.List;

public record MutationBatchResult(List<MutationResult> results) {

    public int totalAffectedRows() {
        return results.stream().mapToInt(MutationResult::affectedRows).sum();
    }
}
