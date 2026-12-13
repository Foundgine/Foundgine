# customer-health-api

Generated from `codegen/definitions/Customer360/integration/services.yaml`. Do not edit.

- Asset: `customer-health-postgres` (postgres), connection string in `FOUNDGINE_SECRET_CUSTOMER_HEALTH_POSTGRES`
- Owns: `CustomerHealth@v1`
- Domain: `customer-health`
- Events topic: `foundgine.api.customer-health-api.events`
- Migrations: `../../../sync/db/customer-health-api/` (copied to `db/` next to the binary)
- Subscribes to: `Customer@v1` from `crm-api`, `BillingAccount@v1` from `finance-api`, `Requester@v1` from `support-api`, `Ticket@v1` from `support-api`

```sh
dotnet run --project services/customer-health-api -- worker
```
