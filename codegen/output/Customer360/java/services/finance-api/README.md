# finance-api

Generated from `codegen/input/Customer360/integration/services.yaml`. Do not edit.

- Asset: `finance-postgres` (postgres), connection string in `FOUNDGINE_SECRET_FINANCE_POSTGRES`
- Owns: `BillingAccount@v1`, `Invoice@v1`, `Payment@v1`
- Domain: `finance` (declared host in enterprise.yaml: `csharp`)
- Events topic: `foundgine.api.finance-api.events`
- Migrations: `../../../sync/db/finance-api/` (applied by the owner API at start-up)
- Listens on: `http://localhost:4812`

```sh
mvn -pl services/finance-api -am package exec:java
```
