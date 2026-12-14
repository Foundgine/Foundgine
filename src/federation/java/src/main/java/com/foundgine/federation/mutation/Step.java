package com.foundgine.federation.mutation;

import java.util.Map;

/** One row to write: where it goes and its complete, bound data. {@code id} is the node name, or {@code node[i]} when repeated. */
public record Step(String id, String service, String model, Map<String, Object> data) {}
