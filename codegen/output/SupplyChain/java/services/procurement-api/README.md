# procurement-api

Generated from `codegen/definitions/SupplyChain/integration/services.yaml`. Do not edit.

- Asset: `procurement-postgres` (postgres), connection string in `FOUNDGINE_SECRET_PROCUREMENT_POSTGRES`
- Owns: `Supplier@v1`, `PurchaseOrder@v1`
- Domain: `procurement` (declared host in enterprise.yaml: `java`)
- Events topic: `foundgine.api.procurement-api.events`
- Migrations: `../../../sync/db/procurement-api/` (applied by the owner API at start-up)
- Listens on: `http://localhost:4861`

```sh
mvn -pl services/procurement-api -am package exec:java
```
