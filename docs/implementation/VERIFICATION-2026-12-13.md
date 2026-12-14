# Verification record — 2026-12-13 archive checkpoint

This record covers the supplied `Foundgine.zip` after the documentation/status cleanup. It is not a full release verification and does not close the 17-area implementation plan.

## Environment

| Tool | Available version / status |
|---|---|
| Python | 3.13.5 |
| Java | OpenJDK 21.0.12 |
| Node | 22.16.0 |
| .NET SDK | Not installed |
| Maven | Not installed |
| JDK 27 | Not installed |
| Docker | Not installed |

## Passed

| Command / check | Result |
|---|---|
| `python3 codegen/generate.py --check` | Passed: 6 models, 4 services, 50 negative cases; C# and Java catalogs current; all 34 synchronization outputs current |
| `python3 -m unittest discover -s src/csharp/Foundgine.Aot/python/tests -v` | 5 tests passed |
| `python3 -m unittest discover -s src/federation/tools/tests -v` | 9 tests passed |
| `sh src/platform/run.sh --compile-only` | Passed: Product Catalog (25 artifacts) and Supply Chain (24 artifacts) compiled |
| `python3 -m unittest -q <module>` for each of the 12 `src/platform/tests/test_*.py` modules | 113 tests discovered; all module runs passed; 2 enterprise bridge comparisons skipped because the CRM/ERP source fixtures are absent |
| `javac --release 21` over `src/java/foundgine-core/src/main/java/com/foundgine/workflow` | Passed |
| `javac --release 21` over the workflow sources, federation YAML reader and `src/federation/java/.../sync` sources | Passed |
| `python3 tools/generate-repo-index.py --check` | Passed; index current |
| `python3 tools/doc-audit-links.py` | Passed; 314 Markdown/text files and HTML local references checked; no missing local links |
| Python cache cleanup check | Passed; no `__pycache__` directories or `.pyc` files remain |

The platform test modules were executed separately because the monolithic `sh src/platform/run.sh` invocation exceeded the execution window. The monolithic invocation itself is not recorded as passed.

## Not run / blocked

- C#: `dotnet build`, `dotnet test`, source-generator compilation and generated workspace build — .NET SDK unavailable.
- Java: full Maven reactor and JDK 27 tests — Maven and JDK 27 unavailable. Direct `javac --release 21` checks cover only the listed SDK-independent source sets.
- Temporal: real SDK-backed worker compilation, test-server execution and deterministic replay — Maven/.NET SDK dependencies unavailable.
- Databases: EF Core/JPA bootstrap, migration apply/rollback, schema drift, outbox/inbox transactions and PostgreSQL/SQL Server integration — no .NET/Maven toolchains or database services.
- Kafka/CDC: concrete Kafka client behavior, Debezium connector registration, delivery/retry/reconciliation and origin filtering against Kafka Connect — no Docker/Kafka infrastructure.
- Redis: cache/invalidation, generation fencing and distributed consistency under multi-process failure — no Redis infrastructure and implementation remains open.
- CI/CD: no hosted workflow run was triggered or inspected from this archive.
- Release packaging: no NuGet/Maven package build, signing or publication was performed.

## Important interpretation

- Python generator freshness proves only that committed generated outputs match the current YAML and generator implementation. It does not prove the generated C# or Java application compiles or behaves correctly.
- The Java direct compilation is not a substitute for Maven dependency resolution, JUnit, JDK 27 or Temporal SDK tests.
- The two skipped platform bridge tests are not passes; they are skipped due to absent enterprise CRM/ERP fixtures.
- Source inspection does not establish a live provider, production readiness or security certification.
