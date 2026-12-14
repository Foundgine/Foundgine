# crm-api

Generated from `codegen/definitions/Customer360/integration/services.yaml`. Do not edit.

- Asset: `crm-postgres` (postgres), connection string in `FOUNDGINE_SECRET_CRM_POSTGRES`
- Owns: `Customer@v1`
- Domain: `crm` (declared host in enterprise.yaml: `csharp`)
- Events topic: `foundgine.api.crm-api.events`
- Migrations: `../../../sync/db/crm-api/` (copied to `db/` next to the binary)
- Listens on: `http://localhost:4811`

```sh
dotnet run --project services/crm-api
```
