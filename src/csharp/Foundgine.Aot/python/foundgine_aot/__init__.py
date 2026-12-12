"""Shared, deterministic source-generation primitives for Foundgine AOT tooling."""
from .engine import (
    CSHARP_NULLABLE_DIRECTIVE,
    GENERATED_HEADER,
    JAVA_GENERATED_ANNOTATION,
    JAVA_GENERATED_IMPORT,
    JAVA_SOURCE_CONVENTION,
    csharp_string,
    java_string,
    render_lines,
    write_outputs,
)

__all__ = [
    "CSHARP_NULLABLE_DIRECTIVE",
    "GENERATED_HEADER",
    "JAVA_GENERATED_ANNOTATION",
    "JAVA_GENERATED_IMPORT",
    "JAVA_SOURCE_CONVENTION",
    "csharp_string",
    "java_string",
    "render_lines",
    "write_outputs",
]
