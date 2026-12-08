

# Enterprise Platform — Foundgine E2E Example

An end-to-end enterprise integration demonstrating how CRM and ERP systems can work together through Foundgine, Temporal, and Keycloak.

The example combines independent services, databases, workflow orchestration, identity management, and MCP endpoints into an executable integration environment.

## Architecture

### Grounded business intent orchestration

The orchestration module now includes a deterministic L0–L8 semantic grounding increment (`ComposedVocabulary`, `LexicalGrounder`, `GroundedIntentWorkflow`). It records a grounding snapshot as a Temporal local activity, resolves customer names against tenant-scoped CRM candidates, automatically grounds a unique match, and pauses for an authenticated selection when multiple matches exist. The `resolve_business_intent` MCP tool signals the original workflow, which resumes into the existing `OpenIntentStitchWorkflow` child. See [grounded intent orchestration](docs/grounded-intent-orchestration.md) for the exact scope and verification limits. The authenticated CRM MCP tools are enabled when both `Mcp:Enabled` and `Temporal:Enabled` are true. Keycloak supplies tenant and caller identity; the model cannot supply either.


| Component | Technology | Responsibility |
|---|---|---|
| CRM | .NET 10, Foundgine, EF Core | Customer and commercial operations |
| CRM database | SQL Server | CRM persistence |
| ERP | Java, Spring Boot, JPA | Enterprise resource planning |
| ERP database | PostgreSQL | ERP persistence |
| Workflow orchestration | Temporal | Cross-system workflow execution |
| Identity | Keycloak | Authentication and authorization |
| Integration contracts | Shared contracts | Cross-service data consistency |
| AI negotiation | Microsoft Agent Framework | Bot-assisted negotiation |
| MCP | Foundgine MCP | Tenant-scoped read tools, business-intent submission and constrained clarification resolution |

CRM and ERP remain independently deployable applications. Temporal coordinates workflows that span both systems.

## YAML-first semantic configuration

The enterprise sample now uses the Foundgine YAML v1 compiler in both bounded contexts:

- `crm/src/Crm.Api/Configuration/crm.yaml` declares CRM entity identities, aliases, direct relationships and SQL Server source descriptors.
- `erp/src/main/resources/foundgine/erp.yaml` declares ERP entity identities, aliases, direct relationships and PostgreSQL source descriptors.

Each host compiles its YAML document during Foundgine model construction, materializes the semantic overlay, compiles the selected DB integration plan into Core `IntegrationMetadata`, and registers both with the existing `MetadataRegistry`. The two YAML documents remain separate: CRM and ERP do not share a database, model registry, or authorization context.
The Temporal workflow-metadata generator and compiler checks reference the canonical C# Advanced sample project directly; there is no duplicate `foundgine/samples/SupplyChain` model project. They consume the YAML semantic overlay and `IntegrationMetadata` from that model before projecting workflow-specific domain metadata. Temporal workflow planning remains a separate projection; it does not replace Foundgine execution or merge the CRM/ERP bounded contexts.

YAML now owns weighted entity and relationship aliases, direct semantic relationships, explicit relationship join keys and provider-neutral DB source descriptors. Fluent configuration and host code still own tenant/role authorization, EF Core/JPA physical mappings, database constraints and transactions, Keycloak identity, and Temporal workflow/activity registration. The YAML DB source references are compiled descriptors; they do not replace the host's configured connection pools or activate an independent persistence runtime. This preserves the existing bounded-context execution architecture while making semantic topology declarative.

## Repository structure

```text
.
├── crm/
│   ├── src/
│   │   ├── Crm.Api/
│   │   └── Crm.Worker/
│   └── tests/
├── erp/
│   └── ...
├── temporal/
│   └── workflows/
├── contracts/
├── e2e/
│   └── selftest/
├── scripts/
├── docs/
│   ├── implementation-plan.txt
│   ├── decisions.md
│   ├── fulfilment.md
│   ├── quote-to-order.md
│   ├── customer-to-cash-temporal.md
│   ├── keycloak.md
│   ├── mcp.md
│   ├── bot-negotiation.md
│   └── foundgine-erp-model.md
├── docs-site/
├── start.sh
└── README.md
```

The repository also contains checkpoint documentation describing implementation progress and design decisions.

## Prerequisites

Install the following tools:

- Docker and Docker Compose
- .NET 10 SDK
- Java SDK compatible with the ERP and Temporal workflow modules
- Maven
- Node.js and npm, if working with the TypeScript components
- Git

Docker must be running before starting the infrastructure.

## Quick start

Start the infrastructure:

```bash
./start.sh
```

This starts the development dependencies, including:

- SQL Server for CRM
- PostgreSQL for ERP
- Temporal

Start the applications separately using the commands below.

### Default development endpoints

| Service | Address |
|---|---|
| CRM API | http://localhost:5000 |
| ERP API | http://localhost:8082 |
| SQL Server | localhost:1433 |
| PostgreSQL | localhost:5434 |
| Temporal | Configured by the local Temporal infrastructure |

### Default development database configuration

CRM SQL Server:

```text
Host: localhost
Port: 1433
User: sa
Password: Crm_dev_pw1!
```

ERP PostgreSQL:

```text
Host: localhost
Port: 5434
Database: erp
User: erp
Password: erp_dev_pw
```

These credentials are for local development only. Do not use them in production.

## CRM

The CRM application is implemented using .NET 10, Foundgine, Entity Framework Core, and SQL Server.

It provides the customer and commercial capabilities used by the integration workflows.

### Start the CRM API

```bash
dotnet run --project crm/src/Crm.Api
```

The API is available at:

```text
http://localhost:5000
```

### Start the CRM worker

```bash
dotnet run --project crm/src/Crm.Worker
```

The CRM worker participates in Temporal orchestration using the configured task queue.

### CRM tests

Configure the test database connection:

```powershell
$env:CRM_TEST_CONNECTION="your-test-connection-string"
```

Run the CRM tests:

```bash
dotnet test
```

Use an isolated test database. Do not point automated tests at production data.

## ERP

The ERP application is implemented using Java, Spring Boot, and JPA, with PostgreSQL as its persistence layer.

It provides the ERP-side business capabilities required by the integration.

### Start the ERP API

```bash
mvn -f erp/pom.xml spring-boot:run
```

The API is available at:

```text
http://localhost:8082
```

### ERP tests

Configure the
