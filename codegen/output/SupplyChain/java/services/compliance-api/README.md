# compliance-api

Generated from `codegen/definitions/SupplyChain/integration/services.yaml`. Do not edit.

- Asset: `compliance-postgres` (postgres), connection string in `FOUNDGINE_SECRET_COMPLIANCE_POSTGRES`
- Owns: `ComplianceProfile@v1`, `ComplianceIncident@v1`
- Domain: `compliance` (declared host in enterprise.yaml: `java`)
- Events topic: `foundgine.api.compliance-api.events`
- Migrations: `../../../sync/db/compliance-api/` (applied by the owner API at start-up)
- Listens on: `http://localhost:4863`

```sh
mvn -pl services/compliance-api -am package exec:java
```
