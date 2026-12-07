package com.foundgine.runtime;

import java.util.List;

public record MutationPlanOperation(
        int index, String entity, String kind, List<String> fields, List<String> returnFields) {

    public MutationPlanOperation {
        fields = fields == null ? List.of() : List.copyOf(fields);
        returnFields = returnFields == null ? List.of() : List.copyOf(returnFields);
    }
}
