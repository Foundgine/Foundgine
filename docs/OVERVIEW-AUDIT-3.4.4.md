# Overview page audit — 3.4.4

Scope: `docs-site/foundgine-overview.html` checked against `src/csharp` and `src/java` at 3.4.4.
Method: each "Illustrative code" section was compared with public types and methods in source. Names, not behaviour, were searched.

## Removed (feature or API has no match in source)

| Section id | Named in the page | Source |
|---|---|---|
| `value-converters-nulls` | `ISemanticValueConverter`, `HasConverter` | none |
| `recursive-hierarchies` | recursive CTE lowering | none |
| `domain-invariants-validation` | `ISemanticMutationValidator` | none |
| `mutation-graph-internals` | `SemanticMutationGraphBuilder` | none |
| `cdc-cache-invalidation` | change data capture | none |
| `aggregations-grouping` | `SemanticAggregateQuery` | no public builder found |
| `field-masking-redaction` | `FieldRedactionMode`, `MaskLast4` | none |
| `policy-combinator-algebra` | `CompositeAuthorizationPolicy.AllOf` | none |

## Rewritten with real APIs

| Section id | Now uses |
|---|---|
| `modeling` | `FoundgineModelBuilder<T>`, `HasAlias` |
| `temporal-sagas`, `temporal-compensation-playbook` | `AddFoundgineTemporal(Worker)`, `IFoundgineTemporalSecurityContextFactory`, `FoundgineTemporalSecurityScope`, `IFoundgineTemporalOperation`, `FoundgineProcessDefinition`/`FoundgineProcessStep`, `IFoundgineWarrantIssuer.Issue`; prose rewritten (worker warrant default 10 min, not 60 s) |
| `kms-key-rotation` | `FoundgineKeycloakOptions.TrustedWarrantPublicKeys`, `WarrantKeyId`, `AddFoundgineKeycloak` |
| `orm-sql` (authorization block) | `FoundgineOptions.ConfigureAuthorization`, `AddEntityRule`, `AddFieldRule`, `AddRelationshipRule`; Java policy block removed |
| `graphql-schema-stitching` | `MapFoundgineGraphQL`, `QueryRootRoles`, `Authorize`; federation options removed |
| `events-observability` (first block) | `AddFoundgineGatewayPostgresEventStore`, `AddFoundgineGatewayPostgresOutbox` |
| `repo-tree`, `compliance-framework-mapping` | `AuthorizationDecision` (real record in `Foundgine.Core/Interfaces`) |

## Second pass (this checkpoint)

Removed, no matching source: `sql-dialect-matrix` (no dialect classes; only the PostgreSQL `SqlCompiler` exists), `computed-fields-ast` (`ComputedProperty` and the expression AST do not exist; only a computed-member marker in mapping), `streaming-backpressure`, `batch-mutation-pipelines` (`AtomicityMode` and chunked batches do not exist; `BatchChunkSize` belongs to the Redis result cache), `outbox-webhook-signing` (no signature headers or Ed25519), `spiffe-mtls-mesh`, `rate-limiting-quotas` (only the MCP SSE stream limit returns 429).

Rewritten from source:
- `query-optimizer-internals`: now lists the eight rules that exist (`ProjectionPruningRule`, `PredicatePushdownRule`, `AuthorizationCanonicalizationRule`, `RelationshipTraversalOptimizationRule`, `RelationshipJoinOrderingRule`, `AggregateRelationshipFilterPushdownRule`, `AggregateExistenceCollapseRule`, `AggregateCardinalityOptimizationRule`) with their documented limits. The earlier "projection pruning removes unreferenced columns" claim was wrong: full dead-field pruning is not implemented.
- `hybrid-retrieval-deep`: kept. The strategies exist (`Fuzzy`/pg_trgm, `FullText`, `Search`/pg_search, `Vector`/pgvector, `GraphSimilarity`/Apache AGE, plus an Elasticsearch source). Removed the invented `RetrievalTimeout = 2s` default and replaced the environment-variable switches with `PostgresRetrievalOptions` flags.
- SQL Server and SQLite claims removed from the adoption playbooks, type-system table, provider list and class cards. EF Core can target other databases, but Foundgine ships only a PostgreSQL SQL provider.
- Navigation: 435 links to removed sections deleted from 28 pages and the topic counts recomputed.

`GETTING-STARTED.md`: replaced "the consolidated Maven build has not been verified" with the recorded 28 November 2026 run from `TESTING.md` and the CI job. Maven was not run here (no Maven or network in this environment).

## Current configuration documentation update

The Shop configuration examples in the website overview, home page, start-small guide, `docs/MAPPING.md`, and `docs/wiki/fluent-configuration.md` now follow the current C# and Java comparison samples. The wiki parity guide defines the shared configuration contract and keeps provider/adapter parity separate. This audit is a historical feature/API review, not a substitute for the build/test workflows: use the current [C# workflow](https://github.com/Foundgine/Foundgine/actions/workflows/csharp-build.yml) and [Java workflow](https://github.com/Foundgine/Foundgine/actions/workflows/java-build.yml) runs for the commit being evaluated.
