package com.foundgine.core.execution;

public record ExecutionPageInfo(
        String startCursor, String endCursor, boolean hasNextPage, boolean hasPreviousPage) {}
