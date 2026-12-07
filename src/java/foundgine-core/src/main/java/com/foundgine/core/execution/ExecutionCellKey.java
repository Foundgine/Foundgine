package com.foundgine.core.execution;

import com.foundgine.core.abstractions.EntityId;
import com.foundgine.core.abstractions.FieldId;

public record ExecutionCellKey(int nodeId, EntityId entityId, FieldId fieldId) {}
