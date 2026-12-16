# finance-api

Generated from `codegen/input/Customer360/integration/services.yaml`. Do not edit.

- Asset: `finance-postgres` (postgres), connection string in `FOUNDGINE_SECRET_FINANCE_POSTGRES`
- Owns: `BillingAccount@v1`, `Invoice@v1`, `Payment@v1`
- Domain: `finance` (declared host in enterprise.yaml: `csharp`)
- Events topic: `foundgine.api.finance-api.events`
- Migrations: `../../../sync/db/finance-api/` (copied to `db/` next to the binary)
- Listens on: `http://localhost:4812`

```sh
dotnet run --project services/finance-api
```
