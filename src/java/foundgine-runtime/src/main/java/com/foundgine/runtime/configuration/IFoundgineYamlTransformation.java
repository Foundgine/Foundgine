package com.foundgine.runtime.configuration;

/** Host-owned value transformation referenced by a YAML mapping's transformRef. Must be pure and side-effect free. */
@FunctionalInterface
public interface IFoundgineYamlTransformation {
    Object transform(Object value, String mappingId);
}
