# Foundgine.Aot shared code-generation engine

`python/foundgine_aot` contains the deterministic source-generation primitives
shared by Foundgine's Python-driven AOT tooling:

- generated-file headers and language conventions, including C# nullable enablement
  and the Java `@Generated` marker;
- C# and Java string-literal escaping;
- stable UTF-8/LF source rendering;
- text and byte output writing, stale-output validation and generated-tree pruning.

Application-specific schemas, YAML declarations, domain vocabulary and emitted
catalog contents remain in their owning application. The Customer360 catalog
compiler lives in `src/federation/tools/generate_catalog.py`; the sync-plan and
infrastructure artifact compiler lives in `src/federation/tools/sync_codegen.py`.
Both consume this shared engine rather than maintaining separate file-writing and
drift-checking implementations.

The Python package is intentionally dependency-light and is imported by adding
`src/csharp/Foundgine.Aot/python` to `sys.path`. Application generators install
and declare their own YAML parser dependencies.
