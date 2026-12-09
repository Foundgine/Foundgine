# YAML configuration: declarative model platform extension (Phase 1 specification)

This is part of the one YAML contract (`schemaVersion: 1`); there is no second schema version. Status: **specified and enforced by the Python
reference only.** The C# and Java compilers do not know these constructs yet and the Advanced Supply Chain sample does not use them. See `IMPLEMENTATION-PLAN-declarative-model-platform.md`, Phase 1.

Reference implementation: `tools/yaml-pipeline/yaml_contract.py` (`platform_errors`, `is_platform_document`).
Structural contract: `src/conformance/configuration/schema/foundgine.schema.json` (`schemaVersion` stays `1`).
Shared corpus: `src/conformance/configuration/platform/` with its own `fixture-manifest.json`. The preflight
(`tools/yaml-pipeline/validate_contract.py`) fails unless every invalid fixture reports its exact reason code.

Every semantic error has the form `[code] $.yaml.path: message`.

## Activation

The platform rules apply to a document that declares a platform service (a `services[]` entry without `kind`) or any model `ownership`.
Once active, every model must declare `type` and `ownership`. Documents that use neither (the base fixtures, Advanced Supply Chain, CRM, ERP)
are validated exactly as before.

## What the extension adds

| Construct | Where | Meaning |
|---|---|---|
| `type: atomic \| composite` | model | Locally owned entity, or a locally persisted projection of models other services own. |
| `ownership: {service}` | model | The one owning service. |
| `references: Name@version` | model property | The property holds the referenced model's identifier. |
| platform service (`persistence`, `owns`, `events`, `runtimeTopic`, `subscriptions`, `composition`, `cache`) | `services[]` | A deployable service. A service without `kind` is a platform service; a service with `kind` is the existing operation service. |
| `persistence.inbox: {table}` | platform service | Table in the service's own database where received events are recorded (deduplicated by event id) before anything is written to a composite. |
| `composition.parts[]`, `composition.completeness` | platform service | Inbox-gated composition. A part is `{model, required?, joinProperty}` or `{model, required?, via: {part, property}}` (reached through another part's reference property). `completeness: {timeout, onTimeout: mark-incomplete\|discard}`. |
| `columns.<Property>.name`, `.valueGeneration` | db integration | Physical column name and value generation per property. |
| `identity`, `concurrency` | db integration | Identity-map scope; optimistic-concurrency token for sync version checks. |

## Rules and codes

| Code | Rule |
|---|---|
| `model-missing-type`, `model-missing-ownership` | Every model declares both. |
| `ownership-unknown-service` | The owner is a declared platform service. |
| `owns-unknown-model`, `owns-conflicts-with-ownership`, `owns-missing-model` | `services[].owns` and `models[].ownership` agree in both directions, so each model has exactly one owner. |
| `unknown-persistence-asset`, `shared-persistence-asset`, `duplicate-dbcontext` | One asset and one DbContext per service; no shared database. |
| `invalid-topic-name` | `foundgine.api.{service}.events` and `.runtime`. |
| `subscription-unknown-model`, `subscription-unknown-service`, `subscription-from-self`, `subscription-source-not-owner`, `duplicate-subscription` | A subscription names a model and the service that owns it. |
| `composition-model-not-owned`, `composition-model-not-composite`, `composition-without-sources`, `composite-model-without-composition`, `reconciliation-missing-interval` | Composition shape. |
| `composite-cycle` | No dependency cycle between composite services. |
| `cache-key-unknown-placeholder`, `cache-key-missing-id` | Cache keys use `{service}`, `{model}`, `{id}` and must contain `{id}`. |
| `integration-asset-differs-from-owner` | A db integration uses the owning service's persistence asset. |
| `storage-unknown-property`, `duplicate-column-name` | `key`, `columns`, `indexes` and `foreignKeys` name declared model properties; physical column names are unique. |
| `reference-unknown-model` | A property `references` an undeclared model. |
| `duplicate-service-id` | Service ids are unique across platform and operation services. |

## Not done yet (Phase 1 remainder)

- C# and Java compilers do not parse these constructs; the shared platform corpus is only run by the Python reference.
- The 17 Advanced Supply Chain models are not migrated (no ownership, services or per-column storage facts).
- Errors carry the YAML path but not the source file of an included fragment (`load_with_includes` merges before validating).
- `runtime/kafka.yaml` and `runtime/redis.yaml` (plan 4.3 heading) have no schema yet.

## Open decisions (the plan is silent or self-contradictory)

1. **Cross-service foreign keys.** The plan's own `BusinessUnit` example declares a foreign key to `Company@v1`, which another service
   would own, yet services never share a database. Not enforced either way. Likely rule: a database foreign key only within one
   service; cross-service links use property `references` with no constraint.
2. **`concurrency.property: Version`.** The example's `Version` is not a declared model property, so it is treated as a storage-only
   property and its existence is not checked.
3. **`key`.** The platform form lists property names (plan and Supply Chain sample); the older `valid/db-storage.yaml` fixture lists a column name.
   The storage check therefore applies only to platform documents.
4. **Two ways to name a column.** `propertyMappings` and db-level `valueGeneration` coexist with per-column `name` and
   `valueGeneration`. The plan implies the latter replace the former; since this is a clean implementation, decide whether to drop `propertyMappings` and the db-level `valueGeneration`. Not enforced yet.

## Inbox-gated composition (parts)

Models are never copied between services. A composite model is its own locally persisted table, built from atomic models other services own
and publish through their transactional outbox. With `composition.parts` declared:

- Every received event is first recorded in the service's inbox (`persistence.inbox`), so duplicates and out-of-order delivery are harmless.
- **Insert:** the composite row for a key is created only once every `required` part (default `true`) has arrived. Until then the entity is pending;
  after `completeness.timeout` it is marked incomplete (`mark-incomplete`) or dropped (`discard`).
- **Update:** if the composite row already exists, an incoming part event updates it immediately. Waiting only ever gates insertions.
- A part joins the composite key through `joinProperty` (a property of the part model) or `via` (a property of another declared part that `references` this part's model).

| Code | Rule |
|---|---|
| `composition-part-unknown-model`, `composition-part-not-subscribed`, `duplicate-composition-part` | A part must be a known model, subscribed by the service, declared once. |
| `composition-part-unknown-property`, `composition-via-unknown-part`, `composition-via-not-reference` | Join properties must exist; `via.part` must be another declared part and the property must reference this part's model. |
| `composition-no-required-part` | At least one part must be required. |
| `composition-parts-missing-inbox` | Parts need `persistence.inbox`. |

Schema rules: a part has exactly one of `joinProperty` and `via`; `parts` requires `completeness`. Status: Python reference and Java port (uncompiled);
the runtime routine itself (inbox table, completeness check) is not written yet.
