# support-api

Generated from `codegen/definitions/Customer360/integration/services.yaml`. Do not edit.

- Asset: `support-postgres` (postgres), connection string in `FOUNDGINE_SECRET_SUPPORT_POSTGRES`
- Owns: `Requester@v1`, `Ticket@v1`
- Domain: `support` (declared host in enterprise.yaml: `java`)
- Events topic: `foundgine.api.support-api.events`
- Migrations: `../../../sync/db/support-api/` (applied by the owner API at start-up)
- Listens on: `http://localhost:4813`

```sh
mvn -pl services/support-api -am package exec:java
```
