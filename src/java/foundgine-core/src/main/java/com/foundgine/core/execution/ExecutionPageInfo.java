package com.foundgine.core.execution;

/** Java implementation corresponding to {@code Foundgine.Core.Execution.ExecutionPageInfo}. */
public record ExecutionPageInfo(
        String startCursor, String endCursor, boolean hasNextPage, boolean hasPreviousPage) {}
