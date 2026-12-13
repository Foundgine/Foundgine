# logistics-api

Generated from `codegen/definitions/SupplyChain/integration/services.yaml`. Do not edit.

- Asset: `logistics-postgres` (postgres), connection string in `FOUNDGINE_SECRET_LOGISTICS_POSTGRES`
- Owns: `CarrierAccount@v1`, `Shipment@v1`
- Domain: `logistics` (declared host in enterprise.yaml: `java`)
- Events topic: `foundgine.api.logistics-api.events`
- Migrations: `../../../sync/db/logistics-api/` (copied to `db/` next to the binary)
- Listens on: `http://localhost:4862`

```sh
dotnet run --project services/logistics-api
```
