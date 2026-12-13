# logistics-api

Generated from `codegen/definitions/SupplyChain/integration/services.yaml`. Do not edit.

- Asset: `logistics-postgres` (postgres), connection string in `FOUNDGINE_SECRET_LOGISTICS_POSTGRES`
- Owns: `CarrierAccount@v1`, `Shipment@v1`
- Domain: `logistics` (declared host in enterprise.yaml: `java`)
- Events topic: `foundgine.api.logistics-api.events`
- Migrations: `../../../sync/db/logistics-api/` (applied by the owner API at start-up)
- Listens on: `http://localhost:4862`

```sh
mvn -pl services/logistics-api -am package exec:java
```
