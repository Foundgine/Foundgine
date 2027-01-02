# commerce-api

Generated from `codegen/input/Customer360/integration/services.yaml`. Do not edit.

- Asset: `commerce-postgres` (postgres), connection string in `FOUNDGINE_SECRET_COMMERCE_POSTGRES`
- Owns: `CommerceAccount@v1`, `Order@v1`, `Shipment@v1`, `Return@v1`
- Domain: `commerce` (declared host in enterprise.yaml: `csharp`)
- Events topic: `foundgine.api.commerce-api.events`
- Migrations: `../../../sync/db/commerce-api/` (applied by the owner API at start-up)
- Listens on: `http://localhost:4814`

```sh
mvn -pl services/commerce-api -am package exec:java
```
