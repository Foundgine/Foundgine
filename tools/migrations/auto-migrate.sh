#!/usr/bin/env bash
# Detects model changes that no migration covers and (optionally) generates the missing migration,
# for both the C# (EF Core) and Java (Flyway, foundgine-migrations) toolchains.
#
#   tools/migrations/auto-migrate.sh check    [csharp|java|all]   exit 1 when a model change has no migration
#   tools/migrations/auto-migrate.sh generate [csharp|java|all]   write the missing migration(s)
#
# Neither toolchain needs a database for this: `dotnet ef migrations add/has-pending-model-changes` and the Java
# `migrations add/has-pending-model-changes` only compare the model with the committed snapshot.
#
# Exit codes: 0 nothing to do / generated cleanly, 1 pending changes (check mode), 2 tool or usage error,
#             4 generated, but the migration drops tables or columns and needs a human review
#             (override with AUTO_MIGRATE_ALLOW_DESTRUCTIVE=true).
#
# Environment: BASE_REF  git ref the ERP schema change is measured against (default origin/main)
#              MIGRATION_NAME   name suffix (default "ModelChange<UTC timestamp>", EF needs unique names)
#              AUTO_MIGRATE_ALLOW_DESTRUCTIVE   "true" accepts DropTable/DropColumn operations
set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"

# --- Projects covered. Add a line to cover another project. -----------------------------------------------------
# C#: "project dir|DbContext|migrations output dir|optional command run from the repo root after a safe generate"
CSHARP_PROJECTS=(
  "src/csharp/samples/Foundgine.SupplyChain|FoundgineDbContext|Migrations|"
  # Enterprise CRM (SQL Server). Its migration history is checksummed: register the new migration and regenerate the catalog.
  "src/enterprise/crm/src/Crm.Api|FoundgineDbContext|Migrations|python3 src/enterprise/scripts/register-efcore-migrations.py"
)
JAVA_PROJECTS=(
  "src/java/samples/foundgine-supply-chain"
)
# -----------------------------------------------------------------------------------------------------------------

MODE="${1:-check}"
TARGET="${2:-all}"
NAME="${MIGRATION_NAME:-ModelChange$(date -u +%Y%m%d%H%M%S)}"
ALLOW_DESTRUCTIVE="${AUTO_MIGRATE_ALLOW_DESTRUCTIVE:-false}"
RC=0

note() { printf '%s\n' "$*"; }
die()  { printf 'error: %s\n' "$*" >&2; exit 2; }
bump() { [ "$1" -gt "$RC" ] && RC="$1"; return 0; }

case "$MODE" in check|generate) ;; *) die "usage: $0 <check|generate> [csharp|java|all]" ;; esac
case "$TARGET" in csharp|java|all) ;; *) die "usage: $0 <check|generate> [csharp|java|all]" ;; esac

# Files in <dir> newer than the marker file (i.e. produced by the command that just ran).
new_files() { find "$1" -type f -newer "$2" ! -name '.marker*' 2>/dev/null | sort; }

check_destructive() { # <label> <files...>
  local label="$1"; shift
  [ "$ALLOW_DESTRUCTIVE" = "true" ] && return 0
  if grep -n -E 'migrationBuilder\.(DropTable|DropColumn)|^\s*(DROP TABLE|ALTER TABLE .* DROP COLUMN)' "$@" 2>/dev/null; then
    printf '::warning::%s: the generated migration drops a table or column (a rename shows up as drop + add). Review it, or rerun with AUTO_MIGRATE_ALLOW_DESTRUCTIVE=true.\n' "$label"
    return 1
  fi
  return 0
}

run_csharp() {
  command -v dotnet >/dev/null 2>&1 || die "dotnet SDK not found"
  dotnet ef --version >/dev/null 2>&1 || die "dotnet-ef not found: dotnet tool install --global dotnet-ef --version 10.0.14"
  local spec project context outdir hook out
  for spec in "${CSHARP_PROJECTS[@]}"; do
    IFS='|' read -r project context outdir hook <<<"$spec"
    local dir="$ROOT/$project"
    note "== C#: $project"
    out="$(dotnet ef migrations has-pending-model-changes --project "$dir" --startup-project "$dir" --context "$context" 2>&1)"
    if grep -q 'No changes have been made' <<<"$out"; then note "   model matches the last migration"; continue; fi
    if ! grep -q 'Changes have been made' <<<"$out"; then printf '%s\n' "$out" >&2; die "could not determine pending changes for $project"; fi
    note "   model has changes that no migration covers"
    if [ "$MODE" = "check" ]; then bump 1; continue; fi
    local marker; marker="$(mktemp "$dir/.marker.XXXXXX")"
    dotnet ef migrations add "$NAME" --project "$dir" --startup-project "$dir" --context "$context" --output-dir "$outdir" \
      || { rm -f "$marker"; die "dotnet ef migrations add failed for $project"; }
    local files; files="$(new_files "$dir/$outdir" "$marker"; [ -f "$dir/$outdir/${context}ModelSnapshot.cs" ] && echo "$dir/$outdir/${context}ModelSnapshot.cs")"
    rm -f "$marker"
    note "   generated:"; printf '     %s\n' $(sort -u <<<"$files" | sed "s|$ROOT/||")
    # shellcheck disable=SC2046
    if check_destructive "C# $project" $(grep -v 'Snapshot\|Designer' <<<"$files" | sort -u); then
      [ -z "$hook" ] || (cd "$ROOT" && eval "$hook") || die "post-generate step failed for $project: $hook"
    else
      bump 4
    fi
  done
}

run_java() {
  command -v mvn >/dev/null 2>&1 || die "Maven not found"
  local project out
  for project in "${JAVA_PROJECTS[@]}"; do
    local dir="$ROOT/$project"
    note "== Java: $project"
    [ -x "$dir/migrations.sh" ] || die "$project/migrations.sh is missing or not executable"
    out="$("$dir/migrations.sh" migrations has-pending-model-changes 2>&1)"; local rc=$?
    if [ $rc -eq 0 ]; then note "   model matches the last migration"; continue; fi
    if ! grep -q 'no migration covers' <<<"$out"; then printf '%s\n' "$out" >&2; die "could not determine pending changes for $project"; fi
    printf '%s\n' "$out" | sed 's/^/   /'
    if [ "$MODE" = "check" ]; then bump 1; continue; fi
    # The CLI lists the operations first, so destructive changes are known before anything is written.
    if [ "$ALLOW_DESTRUCTIVE" != "true" ] && grep -q -E '^\s+drop (table|column) ' <<<"$out"; then
      printf '::warning::Java %s: the pending change drops a table or column (renames are not inferred). Write the migration by hand or rerun with AUTO_MIGRATE_ALLOW_DESTRUCTIVE=true.\n' "$project"
      bump 4; continue
    fi
    "$dir/migrations.sh" migrations add "$NAME" || die "migrations add failed for $project"
  done
}

# Enterprise ERP (Java, PostgreSQL): the schema is hand-written Flyway SQL, so the draft is derived from the change in the
# YAML-derived expected schema against the base branch (BASE_REF, default origin/main). Unsafe changes are never guessed.
run_erp() {
  command -v python3 >/dev/null 2>&1 || die "python3 not found"
  note "== Java (enterprise ERP): src/enterprise/erp"
  local args=(--base "${BASE_REF:-origin/main}" --name "${ERP_MIGRATION_NAME:-model_change}")
  [ "$MODE" = "check" ] && args+=(--check)
  python3 "$ROOT/src/enterprise/scripts/generate-erp-migration.py" "${args[@]}"
  local rc=$?
  case "$rc" in 0) ;; 1|4) bump "$rc" ;; *) die "generate-erp-migration.py failed" ;; esac
}

if [ "$TARGET" = "csharp" ] || [ "$TARGET" = "all" ]; then run_csharp; fi
if [ "$TARGET" = "java" ]   || [ "$TARGET" = "all" ]; then run_java; run_erp; fi

case "$RC" in
  0) note "Migrations are up to date." ;;
  1) note "Model changes without a migration. Run: tools/migrations/auto-migrate.sh generate" ;;
  4) note "A generated or pending migration is destructive and needs review." ;;
esac
exit "$RC"
