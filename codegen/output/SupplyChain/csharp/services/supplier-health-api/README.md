# supplier-health-api

Generated from `codegen/definitions/SupplyChain/integration/services.yaml`. Do not edit.

- Asset: `supplier-health-postgres` (postgres), connection string in `FOUNDGINE_SECRET_SUPPLIER_HEALTH_POSTGRES`
- Owns: `SupplierHealth@v1`
- Domain: `supplier-health`
- Events topic: `foundgine.api.supplier-health-api.events`
- Migrations: `../../../sync/db/supplier-health-api/` (copied to `db/` next to the binary)
- Subscribes to: `Supplier@v1` from `procurement-api`, `CarrierAccount@v1` from `logistics-api`, `ComplianceProfile@v1` from `compliance-api`, `ComplianceIncident@v1` from `compliance-api`

```sh
dotnet run --project services/supplier-health-api -- worker
```
