# Automatic migrations (C# and Java)

`auto-migrate.sh` finds model changes that no migration covers and writes the missing migration, using the
existing tools of each language:

| Language | Detect | Generate | Applied at startup (already in the samples) |
|---|---|---|---|
| C# | `dotnet ef migrations has-pending-model-changes` | `dotnet ef migrations add` | `Database:MigrateOnStart` |
| Java | `migrations has-pending-model-changes` | `migrations add` (Flyway `V*.sql`) | `SUPPLYCHAIN_MIGRATE_ON_START` |

```sh
tools/migrations/auto-migrate.sh check    [csharp|java|all]   # exit 1 if a model change has no migration
tools/migrations/auto-migrate.sh generate [csharp|java|all]   # write the missing migration(s)
```

Neither toolchain needs a database for this. Requirements: .NET SDK 10 with `dotnet-ef` 10.0.14, and Maven with JDK 27
(and the Java modules installed locally, see the workflow).

## CI

There is no workflow for this any more (`.github/workflows/auto-migrations.yml` was removed). Run
`tools/migrations/auto-migrate.sh check` or `generate` locally before committing a model change.

## Adding another project

Add a line to `CSHARP_PROJECTS` (`path|DbContext|output dir`, needs an `IDesignTimeDbContextFactory`) or `JAVA_PROJECTS`
(needs `migrations.sh` and `foundgine-migrations.properties`) at the top of the script.

## Enterprise (`src/enterprise`)

| Stream | What happens on a model change |
|---|---|
| CRM, C# EF Core / SQL Server | `dotnet ef migrations add`, then `scripts/register-efcore-migrations.py` appends it to `database-migrations.yaml` and regenerates the checksum catalog. |
| ERP, Java Flyway / PostgreSQL | `scripts/generate-erp-migration.py` diffs `generated/expected-database-schema.v1.json` against the base branch (`BASE_REF`, default `origin/main`) and drafts `V<next>__model_change.sql`, registers it and regenerates the catalog. |

The ERP schema is owned by hand-written SQL, so the drafter only writes what it can derive safely: new tables, new
nullable columns, new indexes. It writes **nothing** and exits 4 for anything else: dropped tables or columns, type,
length or nullability changes, new `NOT NULL` columns on existing tables (need a default or backfill), checks, foreign
keys (the snapshot has names, not expressions) and decimals (the ERP snapshot has no precision). Those need a
hand-written migration. If the branch already adds a Flyway file, it is assumed to cover the change, so reruns do not
add a second one. Strings without a declared length are drafted as `text`, because the snapshot carries no length.

Existing migrations are never edited (the policy in `src/enterprise/docs/database-migrations-and-schema-drift.md`); the
catalog drift check (`generate-migration-catalog.py --check`) stays the gate. Two PRs that each add `V7` collide: rebase
and renumber the later one.

## Not covered

The CRM PostgreSQL SQL stream (`crm/src/Crm.Api/db/migrations/001..006`): the canonical persistence model describes the
CRM SQL Server schema only, so there is nothing to derive it from. Live-database verification
(`introspect-database.py`, `verify-schema-drift.py`) remains the existing CI step, not part of this automation.
