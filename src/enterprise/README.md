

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

## YAML-first enterprise definitions

The canonical authoring inputs are `crm/definition/*.yaml` and `erp/definition/*.yaml`. Each domain owns its identity, declared entities/properties, aliases, relationships, persistence descriptors, authorization contract, workflow definitions and integration contracts.

Run the deterministic compiler:

```bash
python3 -m pip install PyYAML
python3 scripts/compile-enterprise-yaml.py
python3 scripts/compile-enterprise-yaml.py --check
```

The compiler validates every definition file and generates the compatibility YAML consumed by the existing CRM and ERP Foundgine configuration loaders (root files `crm.yaml` and `erp.yaml`, each with an include list and a folder of per-database, per-model and per-integration files). `scripts/workflow-codegen/generate.py` validates the workflow plans and generates `generated/workflow-ir.v1.json`, the IR that the plan interpreter executes.

Generated files are marked as generated and must not be edited directly. CI runs both generators in check mode and rejects drift. Only artifacts that a runtime or test consumes are generated; add a generator output together with its first consumer.

**Migration boundary:** this is an incremental YAML-first migration, not yet a fully generated application. The generated compatibility configuration includes only entities that are semantic in the existing Foundgine model; EF-only/JPA-only and infrastructure entities stay in `entities.yaml` as the persistence inventory. EF/JPA mapping details (keys, columns, indexes, constraints), generated Foundgine model registration, API/service implementations and executable Temporal state-machine handlers are still migration work. The handwritten Temporal workflows remain authoritative until the parity gate in `scripts/workflow-codegen/README.md` passes. See [DEFINITION-ARCHITECTURE.md](DEFINITION-ARCHITECTURE.md) for the authoring layout, invariants and remaining work.

## Repository structure

```text
.
├── crm/                  .NET 10 CRM: definition/ (YAML), src/Crm.Api, src/Crm.Worker, tests/
├── erp/                  Java ERP: definition/ (YAML), Spring Boot sources, Flyway migrations, tests
├── temporal/workflows/   Java orchestration workflows, plan interpreter and conformance tests
├── foundgine/            C# workflow metadata compiler, Temporal adapter and checks
├── contracts/            JSON schemas, examples, semantic vocabularies, workflow conformance vectors
├── generated/            workflow-ir.v1.json (generated; do not edit)
├── infrastructure/       Docker Compose files, Dockerfiles, Keycloak realm, demo seed data
├── e2e/                  Docker E2E runner and its mock-stack self-tests
├── scripts/              YAML compiler, workflow codegen, contract validation, demo and check scripts
├── tests/                Python tests for the workflow codegen
├── docs/                 Design notes, tutorial and architecture diagrams
├── DEFINITION-ARCHITECTURE.md
├── start.sh
└── README.md
```

## Prerequisites

Install the following tools:

- Docker and Docker Compose
- .NET 10 SDK
- Java SDK compatible with the ERP and Temporal workflow modules
- Maven
- Node.js and npm, if working with the TypeScript components
- Git

Docker must be running before starting the infrastructure.

## Contract and E2E verification

Run the shared JSON contract fixtures, YAML-derived CRM/ERP semantic vocabularies, and orchestration composition checks together:

```bash
python3 -m pip install jsonschema referencing PyYAML
python3 scripts/validate-all.py
```

The vocabulary generator reads entity names, aliases, relationships, cardinality and relationship join keys from the two domain YAML files. It retains the host persistence mappings and authorization declarations as the source for mapped fields, keys and readable-field boundaries. To regenerate the published vocabulary files after an intentional YAML or host-metadata change:

```bash
python3 scripts/semantic-vocabulary.py --write
python3 scripts/validate-all.py
```

The Docker E2E runner can be exercised without Docker using its mock-stack self-tests:

```bash
bash e2e/selftest/run-selftest.sh
```

For the real CRM → ERP → Temporal journey, prepare the local Foundgine NuGet feed and run:

```bash
bash scripts/pack-foundgine.sh /path/to/Foundgine 3.4.7
bash scripts/demo.sh
```

The `docker-e2e` CI job performs the package preparation, mock self-tests, and real Docker/Temporal demo automatically.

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
