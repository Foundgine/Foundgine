package com.foundgine.runtime;

/** <p> A named, self-contained unit of runtime configuration. */
@FunctionalInterface
public interface IFoundgineCapability {
    void configure(FoundgineCapabilityContext context);
}
