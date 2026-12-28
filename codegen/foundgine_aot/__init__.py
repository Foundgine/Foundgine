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

from .canonical_ir import (
    CanonicalIrError,
    build_ir,
    canonical_json,
    ir_fingerprint,
    snake_case,
)

__all__ = [
    "CanonicalIrError",
    "build_ir",
    "canonical_json",
    "ir_fingerprint",
    "snake_case",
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
