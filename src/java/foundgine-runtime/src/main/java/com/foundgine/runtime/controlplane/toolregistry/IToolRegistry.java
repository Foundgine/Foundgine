package com.foundgine.runtime.controlplane.toolregistry;

import java.util.Collection;
import java.util.Optional;

public interface IToolRegistry {
    Optional<ToolDescriptor> tryGet(String toolName);

    Collection<ToolDescriptor> listActive();

    void register(ToolDescriptor descriptor);
}
