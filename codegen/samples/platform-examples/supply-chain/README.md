# examples/supply-chain

Baseline: `codegen/samples/supply-chain/definitions/supply-chain/advanced.yaml` (YAML v1, 18 models, 18 db integrations).
It is imported, unchanged, with `--v1-bind`; the contracts here only add the workflow and composition layers.

    python -m foundgine_platform compile ../../codegen/samples/platform-examples/supply-chain \
      --v1-bind ../../codegen/samples/supply-chain/definitions/supply-chain/advanced.yaml --out ../../codegen/samples/platform-examples/supply-chain/generated

The sample models are sparse (mostly `Id` plus foreign keys marked `semantic: false`), so readable fields are few;
join keys stay internal and are used only to bind fragments.

## Business services

`services/` declares reusable business capabilities separately from API protocols and workflow mechanics:

- `supplier-risk-review` is backed by the existing `supplier-risk-review` Workflow.
- `inventory-replenishment` binds to a host service handler for domain logic that is not appropriately expressed as a sequence of workflow tasks.

The compiler emits both in `generated/services/service-manifest.v1.json`. Their intent examples are discovery hints, not an allow-list; runtime inference must resolve paraphrases against the complete semantic model and enforce the declared capabilities and caller authorization.

Service input and output references point to independently versioned Evidence contracts in `evidence/business-services.yaml`. The compiler resolves these references and embeds the typed fields in the generated service manifest.

## Cross-domain intent metadata

The compiler emits `generated/services/intent-domain-metadata.v1.json`. It publishes the SupplyChain semantic models, public fields, aliases and weights, services, and reusable subworkflows. The well-known endpoint contract is `GET /.well-known/foundgine/domain-metadata`; see `src/platform/WORKFLOW-DOMAIN-METADATA.md` for the metadata and activity envelope contracts.

The supplier-risk Workflow declares its own intent examples and weighted terms, so it can be discovered as a semantic subworkflow independently of the Service that references it. The inventory-replenishment host Service declares its owning domain explicitly.
