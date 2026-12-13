# crm-api

Generated from `codegen/definitions/Customer360/integration/services.yaml`. Do not edit.

- Asset: `crm-postgres` (postgres), connection string in `FOUNDGINE_SECRET_CRM_POSTGRES`
- Owns: `Customer@v1`
- Domain: `crm` (declared host in enterprise.yaml: `java`)
- Events topic: `foundgine.api.crm-api.events`
- Migrations: `../../../sync/db/crm-api/` (applied by the owner API at start-up)
- Listens on: `http://localhost:4811`

```sh
mvn -pl services/crm-api -am package exec:java
```
