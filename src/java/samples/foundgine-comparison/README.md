# Foundgine vs Spring GraphQL + JPA

The Java comparison sample: one shop application, one legacy PostgreSQL schema, two implementations.

The comparison is about architecture, not a claim that Foundgine replaces Spring, Hibernate or JPA. Foundgine adds a configurable semantic and execution boundary above the persistence provider.

## Shared behavior

- Same PostgreSQL schema and seed data (`db/init.sql`).
- Same GraphQL-only shop API.
- Same JWT bearer issuer, audience and claims.
- Same manager/customer authorization rules.
- Same parity scenarios in `tools/parity.py`.

Rules: managers read all rows; customers read only their own Customer row and Orders derived from the `customer_id` claim, can reach Products and OrderLines through those Orders, and cannot start at `orderLine`. Invalid/missing JWT returns 401; missing `tenant_id` is denied.

## Status

| Part | State |
|---|---|
| `tools/parity.py` | Two-app comparison and one-URL expectation mode are present; not yet executed |

A syntax-only pass is not a substitute for Maven compilation or integration testing. Do not treat the behavior or security assertions below as runtime-verified until `./run.sh` and the parity checks pass.

## YAML-first generated Foundgine model

The Foundgine Shop implementation is generated from `codegen/input/shop-comparison/definitions`. The YAML source of truth declares:

- Semantic models, fields and relationships (`domains/shop/models/*.yaml`).
- PostgreSQL tables, keys and property-to-column mappings (`domains/shop/integrations/*.yaml`).
- The actor claim binding, default-deny customer/manager grants and customer row filters (`authorization.yaml`).
- Target-specific naming (`codegen.yaml`).

Run `python codegen/generate.py --only shop-comparison` to generate both language implementations. For Java, the generator emits `ShopModel.java`, `ShopAuthorizationModel.java`, `Domain.java` and the four JPA entity classes. The JPA annotations and column mappings are therefore generated from the same integration YAML; they are not a second handwritten schema. The `@FoundgineOrmEntity` marker is retained in generated entity classes because the Java AOT processor uses it to produce `GeneratedOrmMaps` and `GeneratedJpaModels`.

For C#, the same generator emits `ShopModel.cs` and `ShopAuthorizationModel.cs` for both the comparison sample and performance benchmark. The C# domain types continue to come from the standard contract target generator.

Only runtime integration code remains handwritten: JWT validation, warrant issuance, host/service composition, GraphQL protocol wiring and application-specific operations. Those components consume generated declarations and do not duplicate semantic, persistence or authorization policy.

Use `python codegen/generate.py --only shop-comparison --check` to verify that generated files match the YAML source.

## What the comparison shows

| Capability | Foundgine Java sample | Spring baseline |
|---|---|---|
| Model relationships | YAML-generated semantic model | Application resolver/data-access code |
| Legacy table/column mapping | YAML-generated JPA and Foundgine mappings | JPA annotations and mapping code |
| Filtering and sorting | Derived from the generated model | Explicit filter/controller and GraphQL schema definitions |
| Authorization | YAML-generated Foundgine policy participates in plan execution | Spring Security plus controller/data-access scoping |
| Persistence | JPA/Hibernate provider | JPA/Hibernate |
| API | Foundgine GraphQL adapter | Spring for GraphQL |

This is an architectural comparison, not a performance result. The filter dialects differ and the parity script is intended to compare equivalent behavior rather than identical syntax.

## Run

```bash
./run.sh
./run.sh check
./run.sh foundgine
```

Requires Docker, JDK 27 and Maven. The repository Maven reactor compiles with `maven.compiler.release=27`. The first command starts PostgreSQL, both applications and the parity comparison. `check` runs baseline expectations; `foundgine` runs the Foundgine application alone.

## Caveats

- No build, runtime or parity result is asserted by this README; execute the commands above before publishing functional claims.
- Warrant signing and replay storage are ephemeral/in-memory in this local sample; multi-instance production use needs durable shared infrastructure and managed keys.
- JPA annotations remain necessary for Hibernate/JPA and are generated from YAML; this is YAML-first generation, not annotation-free persistence.
- This is not a performance benchmark.

## The point of the comparison

Foundgine is intended to let a team define application meaning, persistence mapping, relationships and authorization once in YAML, then generate language-specific adapters that expose those capabilities through different protocols and callers. The generated Java entities retain the Foundgine AOT marker required for compile-time ORM registration.
