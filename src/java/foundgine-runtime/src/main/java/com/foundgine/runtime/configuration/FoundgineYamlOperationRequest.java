package com.foundgine.runtime.configuration;

import com.foundgine.core.semantic.security.execution.SecurityExecutionContext;

public record FoundgineYamlOperationRequest(String domainName, String domainVersion, String modelName,
        String modelVersion, String operationId, Object input, SecurityExecutionContext caller) {}
