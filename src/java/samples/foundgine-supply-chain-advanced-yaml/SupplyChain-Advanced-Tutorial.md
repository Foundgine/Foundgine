# Building the Foundgine Supply Chain "Advanced" Sample (Java) — Step by Step

This tutorial walks through the Java advanced sample's five concerns in order, against the
implementation in `src/java/samples/foundgine-supply-chain-advanced-yaml`, so you can build the module
from an empty Maven project and understand why each piece exists.

> Start with the [Java starter README](../foundgine-supply-chain/README.md) first if you haven't — this tutorial assumes you already know how Foundgine turns a domain model
> into metadata. This sample takes the **fluent configuration** route instead of the starter's
> annotation processor: the domain records carry no Foundgine annotations at all.

---

## 0. Overview and setup

### What you're building

```
AI agent / MCP client
        │  JSON-RPC tools/call over HTTP
        ▼
  AdvancedMcpServer (/mcp)
        │
        ▼
  AdvancedMcpFacade
        │
        ▼
  AdvancedMutationPipeline  →  SupplyChainAuthorization  →  SupplyChainSemanticModel
        │
        ▼
  PlaceOrderService / CancelOrderService  →  PostgreSQL (PostgresSupplyChainStore)
```

### Prerequisites

- **JDK 27**, **Maven 3.9+** (same reactor as the starter)
- **Docker with Compose support** — this sample stores mutation state in real PostgreSQL
- A clone of this repository, building against the `${revision}` reactor exactly like the starter

### Create the module

```bash
mkdir -p src/java/samples/foundgine-supply-chain-advanced-yaml/src/main/java/com/foundgine/samples/supplychain/advanced/yaml
cd src/java/samples/foundgine-supply-chain-advanced-yaml
```

`pom.xml` joins the reactor the same way as the starter, with two additions: a Jackson dependency
(the MCP server encodes/decodes JSON-RPC by hand) and a `postgresql` driver dependency:

```xml
<dependencies>
  <dependency><groupId>io.foundgine</groupId><artifactId
    >foundgine-core</artifactId><version>${revision}</version></dependency>
  <dependency><groupId>io.foundgine</groupId><artifactId
    >foundgine-runtime</artifactId><version>${revision}</version></dependency>
  <dependency><groupId>io.foundgine</groupId><artifactId
    >foundgine-providers</artifactId><version>${revision}</version></dependency>
  <dependency><groupId>com.fasterxml.jackson.core</groupId><artifactId
    >jackson-databind</artifactId></dependency>
  <dependency><groupId>org.postgresql</groupId><artifactId>postgresql</artifactId></dependency>
  <dependency><groupId>org.junit.jupiter</groupId><artifactId>junit-jupiter</artifactId><scope
    >test</scope></dependency>
</dependencies>
```

No annotation processor is needed: this module has no `maven-compiler-plugin` customisation. The
metadata comes from the fluent configuration under
`com.foundgine.samples.supplychain.advanced.yaml.model` (see section 1).

Add `docker-compose.yml` next to the module:

```yaml
services:
  postgres:
    image: postgres:16
    environment:
      POSTGRES_DB: foundgine_supply_chain
      POSTGRES_USER: foundgine
      POSTGRES_PASSWORD: foundgine
    ports:
      - "4429:5432"
    healthcheck:
      test: ["CMD-SHELL", "pg_isready -U foundgine -d foundgine_supply_chain"]
      interval: 2s
      timeout: 3s
      retries: 20
```

```bash
docker compose up -d postgres
```

---

## 1. Domain and semantic model

Create `domain/Domain.java` with one plain `record` per entity — no Foundgine annotations, no
Foundgine imports. Everything Foundgine needs to know lives in the `model` package, split by
concern and registered in one place, `SupplyChainFoundgineModel`:

| File | Declares |
|---|---|
| `SupplyChainSemanticConfiguration` (generated) | entity naming, dimensions, event markers and alias thresholds from the shared model YAML (`FoundgineModelRegistrar.semantic`) |
| `PersistenceConfigurations` | table, key and indexes (`FoundginePersistenceConfiguration<T>`) |
| `model.identityMaps(...)` | each domain record is its own storage type, so every member maps to the member of the same name (use `FoundgineEntityMap<TModel, TEntity>` only where the names differ) |
| `SupplyChainConnections` | which keys join each pair of related entities |
| `SupplyChainModelConnections` | what a model may visit, how members correspond, and who may follow the connection (`FoundgineModelConnectionConfiguration<T>`) |
| `SupplyChainFoundgineModel` | the single registration point; `build()` validates everything and returns the `MetadataRegistry` |

Because the records have no navigation members, relationships are declared by name
(`hasMany("inventory", InventoryLot.class)`), and each physical join is declared once as a
connection that serves both directions of the relationship. The records double as their own storage
types here, so one line maps every record onto itself (`model.identityMaps(Warehouse.class, ...)`):

```java
static final class WarehouseSemantics extends FoundgineModelConfiguration<Warehouse> {
    @Override
    public void configure(FoundgineModelBuilder<Warehouse> model) {
        model.toEntity("Warehouse");
        model.hasFieldNaming(FieldNaming.PASCAL_CASE);   // semantic fields are Id, Name, TenantId...
        model.hasDimension(Warehouse::businessUnitId).as("businessUnit");
        model.hasDimension(Warehouse::tenantId).as("tenant");
        model.hasMany("inventory", InventoryLot.class);
        model.hasOne("businessUnit", BusinessUnit.class);
    }
}

// in SupplyChainConnections
connections.hasRelationship(Warehouse.class, InventoryLot.class)
        .using(Warehouse.class, InventoryLot.class)
        .hasForeignKey(InventoryLot::warehouseId)
        .references(Warehouse::id);
```

When the same two entities are related more than once (`Product` ↔ `ProductComponent` via
`components` and `usedInComponents`), the connection takes the relationship name —
`connections.hasRelationship(Product.class, ProductComponent.class, "components")` — so Foundgine
can tell the joins apart.

### Register everything once, build once

`SupplyChainFoundgineModel` extends `FoundgineModel` and lists every configuration class with
`model.configure(...)`; order does not matter. `build()` validates the whole set and throws one
exception that lists every problem it found (a missing key, an unmapped relationship, mismatched
types), so you fix them in one pass instead of one failure at a time:

```java
public static final IMetadataCatalog Metadata = new SupplyChainFoundgineModel().build();
```

If you also have annotation-generated metadata (the starter's route), `buildInto(registry)` adds
the YAML semantic overlay and compiled integration metadata to that registry alongside fluent host metadata, and refuses to overwrite any entity, model or relationship id
that is already registered, so the two sources can coexist without silently clobbering each other.

### Model connections: field maps, conversions and authorization

A relationship says two entities are related. A **model connection** says what a model may *visit*,
which member corresponds to which entity member, and who is allowed to follow it. This is the
fluent connection declaration, and it is where authorization
predicates are attached. In the sample, a purchase order reaches its supplier through `supplierId`,
and only a caller from the same tenant as the supplier may follow it:

```java
final class SupplyChainModelConnections extends FoundgineModelConnectionConfiguration<PurchaseOrder> {
    @Override
    public void configure(FoundgineModelConnectionBuilder<PurchaseOrder> connections) {
        connections
                .hasConnection("supplier", Supplier.class)
                .maps(PurchaseOrder::supplierId, Supplier::id)
                .authorize(
                        Authorization.Context.class,
                        "SameTenantSupplier",
                        a -> a.context(Authorization.Context::tenantId).eq(a.resource(Supplier::tenantId)));
    }
}
```

- `maps(source, target)` requires both members to have the same Java type.
- A **type conversion** is a third argument. Say the model keeps a numeric code and the entity
  stores it as text (this is an illustration, not part of the sample):
  `.maps(Contract::code, ContractRow::codeNumber, Integer::parseInt)`. Foundgine records the
  conversion as `ConversionMetadata` for that type pair and never calls the function itself; your
  provider does. One conversion exists per type pair.
- `authorize(...)` describes the predicate with a small operand builder, `a.context(...)` for the
  caller and `a.resource(...)` for the connected entity. It is read as data, never executed, and
  only member access, constants, `eq`, `ne`, `and`, `or` and `not` exist, the same subset as the
  .NET expression-tree form. The authorization id is derived from the connection plus the name you
  give it.

**Not covered yet:** composite primary and foreign keys, and conversions on entity maps (they
exist on model connections only). `build()` reports an unsupported shape rather than guessing.

The application `SemanticModel` is generated from the metadata in
`semantics/SupplyChainSemanticModel.java`; the YAML semantic contract is the source of truth for entity aliases and direct relationships; fluent model configuration remains the source of truth for
its domain entities and Product contract versions. The mutation boundary separately builds a small
`SemanticModelBuilder` model for two purely semantic **command entities** that do not correspond to a
domain record. That local command model is not a second declaration of the application domain model:

```java
b.entity(EntityId.create("PlaceOrderCommand"), "PlaceOrderCommand", e -> {
    e.identity(FieldId.create("PlaceOrderCommand", "OrderId"), "OrderId");
    commandField(e, "PlaceOrderCommand", "Actor", String.class);
    commandField(e, "PlaceOrderCommand", "CustomerId", int.class);
    commandField(e, "PlaceOrderCommand", "ProductId", int.class);
    commandField(e, "PlaceOrderCommand", "Quantity", int.class);
    commandField(e, "PlaceOrderCommand", "IdempotencyKey", String.class);
});
```

**Why command entities exist:** `place_order` and `cancel_order` are not CRUD on a single table —
they are business operations with their own inputs. Modeling them as semantic entities means they
flow through the _same_ mutation engine, authorization, and evidence machinery as every other
mutation, instead of being a side channel that bypasses Foundgine's boundary.

The weighted alias model records evidence weights for entity, field and relationship resolution:

| Declaration                                   |             Weight | Scope              |
| --------------------------------------------- | -----------------: | ------------------ |
| `Supplier → Vendor` / `Seller`                |            95 / 90 | Entity alias       |
| `Supplier.Country → State`                    |                 85 | Field alias        |
| `PurchaseOrder → PO` / `POs` / `Buy` / `Buys` | 100 / 95 / 90 / 85 | Entity aliases     |
| `PurchaseOrder.ExpectedArrival → DueDate`     |                 90 | Field alias        |
| `PurchaseOrder.supplier → vendor`             |                 85 | Relationship alias |

These weights are **application-declared evidence strength**, never authority — they can make a
lexical grounding decision more confident, but they cannot create or expand a capability, and each
scope (entity/field/relationship) is checked independently.

**Checkpoint:**

```bash
cd src/java
mvn -pl samples/foundgine-supply-chain-advanced-yaml -am compile
```

---

## 2. Claims and authorization

### Claims — untrusted, narrowing-only evidence

`authorization/claims/Claims.java` validates a `Map<String, String>` of claims a caller might
attach to a request (`scope=read-only`, `warehouse=1,2`, `max_rows=100`, `reason=...`,
`change_ticket=CHG-1234`, `not_after=<ISO-8601>`). Three things matter here:

1. **Reserved/hostile keys are rejected outright.** `role`, `tenant`, `isAdmin`, `permissions`,
   `capabilities`, and `scopes` cannot be supplied as claims — attempting to supply them marks the
   whole claim set as a spoofing attempt (`Severity.HOSTILE`/`SUSPICIOUS`), and
   `Authorization.applyClaims` throws rather than silently drop just that key.
2. **Every validator is a narrowing function**, not a widening one: `scope=read-only` can only make
   an identity more restricted, never less. `warehouse` accepts a comma-separated allow-list of up to
   64 positive integer IDs; it intersects the host-established warehouse set and cannot add a warehouse,
   role, or write grant.
3. **Evidence has an expiry.** If `not_after` is present and expired (or exceeds the maximum
   validity horizon), the associated evidence claims (`reason`, `change_ticket`) are stripped too —
   stale evidence is treated as no evidence.

### Authorization policy

`model/SupplyChainFoundgineModel.java` is the authoritative fluent declaration for
persisted domain entities. Its `FoundgineAuthorization.authorization(model, AuthorizationActor.class)` blocks
bind `tenant_id` and declare role-specific entity, field, relationship, write-operation,
and evidence-conditioned capability grants. The same declaration is consumed by
`AdvancedJpaPolicy`, the semantic intent path, and the runtime adapter in
`authorization/SupplyChainAuthorization.java`.

The runtime adapter does not reconstruct the role matrix. It compiles the fluent
model and applies only validated request-specific narrowing:

- A `warehouse` claim is a comma-separated allow-list of 1–64 positive integer IDs.
  It intersects the host-created `Authorization.Context.allowedWarehouses` set.
- An absent warehouse claim leaves the host allow-list unchanged; an empty effective
  allow-list denies warehouse-scoped rows.
- `scope=read-only` removes write permissions without adding or changing read grants.
- `inventory.reconcile` remains manager-only and requires both `reason` and
  `change_ticket` evidence claims.

The non-persisted `PlaceOrderCommand` and `CancelOrderCommand` entities are declared
separately in `authorization/CommandAuthorizationModel.java`; they are not added to
the JPA domain metadata. Only `CUSTOMER` and `SUPPLY_CHAIN_MANAGER` receive command
create grants. The command services still enforce tenant ownership, customer
ownership, role and read-only rules before committing mutations.

Concrete rules worth noticing:

- `CUSTOMER` cannot read `Supplier`, `SupplierCertification`, `Warehouse`, or
  `InventoryLot` — those are internal supply-side entities.
- `Supplier.RiskScore` is readable only by `ANALYST`/`SUPPLY_CHAIN_MANAGER`.
- `InventoryLot.Quarantined` is readable only by
  `WAREHOUSE_OPERATOR`/`SUPPLY_CHAIN_MANAGER`.
- The manager role is the only role with relationship-write declarations; read
  relationship grants remain role-specific.

This keeps the role contract in the fluent model and the host-derived optional
restrictions in a deny-only adapter, rather than maintaining a second set of
entity/field/relationship rule callbacks.

---

## 3. High-assurance mutation: place and cancel an order

`mutation/AdvancedMutationPipeline.java` is the full path: intent → semantic plan → authorization →
ExecutionIR → provider:

```java
this.engine = new FoundgineMutationEngine(schema, policy, provider, model, null, null, null, null);

public CompletionStage<MutationExecutionResult> placeOrder(String actor, int customerId, int productId,
                                                            int quantity, String idempotencyKey) {
    var op = new SemanticMutationOperation(
        PLACE_ORDER, SemanticMutationKind.CREATE,
        List.of(value(PLACE_ORDER, "Actor", actor), value(PLACE_ORDER, "CustomerId", customerId),
                value(PLACE_ORDER, "ProductId", productId), value(PLACE_ORDER, "Quantity", quantity),
                value(PLACE_ORDER, "IdempotencyKey", idempotencyKey)),
        null, List.of(), List.of(field(PLACE_ORDER, "OrderId")), List.of(), List.of());
    return engine.executeAsync(new SemanticMutationRequest(new SemanticMutationOperationGraph(List.of(op))),
        ExecutionContext.EMPTY, CancellationToken.NONE);
}
```

The engine's `provider` argument is a `DomainMutationProvider` — an application adapter implementing
`IMutationBatchExecutionProvider` and `IMutationSecurityConformanceEvaluator` — that receives the
already-authorized, already-planned `ExecutionMutationIR` and dispatches by command entity name to
either `PlaceOrderService` or `CancelOrderService`:

```java
if ("PlaceOrderCommand".equals(name)) {
    var service = new PlaceOrderService(data);
    var r = service.placeOrder(actor, auth, customerId,
        List.of(new PlaceOrderService.OrderLine(productId, quantity)), idempotencyKey);
    results.add(new MutationResult(1, Map.of(field(PLACE_ORDER, "OrderId"), r.orderId())));
}
```

`PlaceOrderService.placeOrder` enforces the following invariants in this
order:

1. Reject empty line lists and non-positive quantities.
2. Require an idempotency key.
3. Check the caller's role/read-only flag can place orders at all.
4. Compute a **request fingerprint** (SHA-256 of actor + customer + sorted lines) and, under a
   per-key lock, check it against any prior use of the same idempotency key — a replay with the
   _same_ request returns the original result (`replay = true`); a replay with a _different_
   request throws.
5. Verify the customer belongs to the caller's tenant, and (for `CUSTOMER` role) that the actor owns
   that customer.
6. Resolve each product against inventory lots the caller's authorization context can see
   (`auth.allowedWarehouses()`), picking a lot with enough unreserved, unquarantined stock.
7. Compute the total server-side from `Product.unitPrice` — never trust a caller-supplied price.
8. Apply the order, order items, allocations, and inventory decrement atomically, rolling every
   collection back to its pre-mutation snapshot if any step throws.
9. Record the idempotency key against the resulting order id.

`CancelOrderService.cancelOrder` mirrors this shape in reverse: verify the order and actor, restore
the allocated inventory quantity to its original lot, and record a **separate**
`CancellationIdempotencyRecord` keyed by its own idempotency key, so a `place_order` replay key can
never be reused to short-circuit a `cancel_order`, and vice versa.

Run the smoke test to see both operations — and both of their idempotent replays — end to end:

```bash
mvn -pl samples/foundgine-supply-chain-advanced-yaml -am compile exec:java \
  -Dexec.mainClass=com.foundgine.samples.supplychain.advanced.yaml.Main
```

You should see matching `planFingerprint`/`resultFingerprint` pairs for the original call and its
replay, proving the replay didn't re-execute the mutation.

---

## 4. PostgreSQL: the same guarantees against a real database

`postgres/PostgresSupplyChainStore.java` implements the identical `place_order`/`cancel_order`
contract against real PostgreSQL instead of the in-memory fixture, using:

- `pg_advisory_xact_lock(hashtext(?))` on the idempotency key, so two concurrent requests carrying
  the same key serialize instead of racing each other into two different orders.
- A `request_fingerprint` column on `supply_chain_idempotency`, checked with `FOR SHARE` before any
  write — the SQL-level version of the in-memory service's fingerprint check.
- The PostgreSQL schema shape for this sample's entities —
  see `src/main/resources/db/migration/V1__supply_chain_advanced.sql` (`customers`, `products`, `warehouses`,
  `inventory`, `orders`, `order_items`, `order_allocations`, `supply_chain_idempotency`,
  `supply_chain_cancellation_idempotency`) and `db/demo/R__demo_data.sql` for the deterministic fixture data,
  matching `SupplyChainData.seed()` row for row.

`postgres/PostgresAdvancedMutationProvider.java` is the `IMutationBatchExecutionProvider`
implementation that plugs `PostgresSupplyChainStore` into `AdvancedMutationPipeline` in place of the
in-memory `DomainMutationProvider` — swap it in when you construct the pipeline against a real
`Connection` and every guarantee above holds against PostgreSQL instead of a `List` in memory.

The schema is currently owned by the handwritten Flyway baseline. The repository now includes
`foundgine-migrations` and uses it for the starter sample, but the Advanced model is not yet
reconciled with its physical tables; do not generate or apply an Advanced migration until the
[Advanced schema audit](ADVANCED-SCHEMA-AUDIT.md) is completed. With PostgreSQL up, the JPA path
(`AdvancedJpaReads`) applies them on start: `SUPPLYCHAIN_MIGRATE_ON_START` (default true) runs `db/migration`, and
`SUPPLYCHAIN_SEED_DEMO` (default true here) also runs the repeatable demo data in `db/demo`. Hibernate only validates.

---

## 5. MCP transport and adversarial security testing

### The MCP server

`mcp/AdvancedMcpServer.java` hosts `AdvancedMcpFacade` behind a minimal JSON-RPC-over-HTTP `/mcp`
endpoint, using only the JDK's built-in `com.sun.net.httpserver.HttpServer` — no MCP SDK dependency,
the Java sample's own server implementation; its HTTP transport is independent of
`ModelContextProtocol.AspNetCore`. It exposes exactly two tools:

- `foundgine_query` — `{"tool": "capabilities"}` for capability discovery.
- `foundgine_mutation` — `{"tool": "place_order", "actor": ..., "customerId": ..., "productId": ...,
"quantity": ..., "idempotencyKey": ...}` or the `cancel_order` equivalent.

```bash
mvn -pl samples/foundgine-supply-chain-advanced-yaml -am compile exec:java \
  -Dexec.mainClass=com.foundgine.samples.supplychain.advanced.yaml.mcp.AdvancedMcpServer
```

`mcp/AdvancedMcpClientDemo.java` is a matching raw-HTTP client (`java.net.http.HttpClient`,
protocol version `2025-06-18`) that calls the server the same way any MCP-compatible client would —
run it against a running server to see `place_order` and `cancel_order` executed over the wire.

### Adversarial invariants

`scenarios/Scenarios.java` and `scenarios/ScenariosAdversarialInvariants.java` are the Java
security test coverage for (`RecursiveSupplierRiskTests`, graph
security boundary, sensitive-field authorization) — but run against the **live** semantic model and
authorization context built in steps 1–2, not a disconnected fixture:

- **Recursive supplier risk** — the same cycle-safe BOM traversal as the starter's `Scenarios`, but
  now evaluated through `Authorization.Context` so a caller without a warehouse grant simply doesn't
  see risk exposure for products only stocked there.
- **Fulfillment risk** — computes shortage (`demand - available - inbound`) per product across the
  caller's authorized warehouses, exercising the same relationship traversal
  (`Product → InventoryLot → Warehouse`) the authorization rules in step 2 gate.
- **Tenant isolation** — `Authorization.canReadWarehouse` denies warehouse 3 (`tenant-b`) to a
  `tenant-a` context, the same invariant asserted in the starter, now checked as part of a scenario
  that also touches the semantic model and claims machinery.

Run the smoke test one more time and read its output against this section — `Main` prints the
detected cycle count, fulfillment row count, and the plan/result fingerprints for both mutations, so
you can see every piece from steps 1–5 exercised together in one process.

---

## Where this leaves you

You now have the full **MCP → semantic model → authorization → mutation engine → PostgreSQL** path
working in Java, with claims-based scope reduction, high-assurance `place_order`/`cancel_order`,
and the adversarial invariants that prove the boundary holds under malformed and untrusted input.

The Java advanced sample includes the ambiguity-resolution capability
(`find_top_supplier_overdue_orders`), the PostgreSQL retrieval strategies (`pg_trgm` fuzzy,
full-text, optional `pg_search`/BM25, optional Apache AGE graph similarity), and the GraphQL/Hot
Chocolate surface. The Java sample's retrieval and GraphQL integration surfaces are maintained separately.
as the next parity work for this module.

## YAML-first semantic topology

The canonical `codegen/input/supply-chain/definitions/advanced.yaml` owns entity aliases, direct relationships, Product v1/v2 selection and the provider-neutral DB source inventory; Maven maps it into this sample at `/foundgine/advanced.yaml`. The model compiles and composes the semantic overlay into the ordinary metadata registry. Fluent declarations remain for dimensions, event markers, field aliases, constraints, capabilities, authorization, JPA mappings and physical connections.
