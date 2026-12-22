# Repository consistency

Updated 15 December 2026.

## Release version

The current source/package version is **3.4.10**. The .NET `VersionPrefix`, Java Maven `revision`, enterprise CRM/ERP dependency declarations, SDK package metadata, MCP manifests and release-facing website metadata are aligned to that version. Historical changelog entries retain their original release numbers.

## Language positioning

C# and Java are independent Foundgine SDK implementations. Each runtime has its own implementation, idiomatic APIs and provider integrations. Shared conformance fixtures and parity tests define cross-runtime behavioral expectations.

## Documentation and packaging

The repository documentation, website snapshots, SDK metadata, MCP manifests and generated repository indexes are maintained against the same release version. Checkpoint-era authoring notes and implementation-provenance wording have been removed from current product documentation. This maintenance pass does not claim that builds or runtime tests have passed.

## YAML stitching

The C# and Java YAML stitching executors support segmented parent/child reads with:
- a required host-owned security context for each segment;
- distinct warrant identities between parent and child segments;
- immutable join-key snapshots passed to child request factories;
- a configurable maximum distinct join-key count (default 10,000);
- fail-closed behavior when the fan-out bound is exceeded.

The two implementations retain equivalent contract behavior while using their respective runtime types and collection APIs.

## Maintenance scope

This bundle includes the repository source, samples, tests, documentation, website assets and SDK/package metadata. It is supplied as a source checkpoint for the repository owner to build and exercise in their environment.
