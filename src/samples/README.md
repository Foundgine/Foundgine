# Shared sample definitions

This directory is reserved for language-neutral contracts and fixtures consumed by multiple projects. It is not a miscellaneous source-code area. C# and Java hosts, tests, build files and runtime configuration remain in their respective project trees.

## Supply Chain contracts

Both Supply Chain roots live in `supply-chain/definitions/supply-chain/`, allowing them to share provider assets without copying them:

- `advanced.yaml` plus `advanced/` is the shared Advanced semantic overlay and its model, integration and authorization declarations. C# and Java Advanced hosts consume this same tree.
- `yaml-only.yaml` plus `yaml-only/` is the separate YAML-only contract. Its C# and Java hosts consume this same tree.
- `assets/supplychain-postgres.yaml` is the one canonical PostgreSQL asset referenced by both roots.
- `src/samples/supply-chain/database/schema.sql` is the generated/reference PostgreSQL schema for the YAML-only contract.

Do not add language-specific source or duplicate contract files here. Update the canonical definition and its consuming project references instead.

Validate the YAML-only sample from the repository root:

```bash
python tools/check-advanced-yaml-sample.py
```
