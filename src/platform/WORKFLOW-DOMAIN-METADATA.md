# Workflow-level domain metadata and semantic subworkflow grounding

## Purpose

A domain API publishes what its bounded context understands and which business capabilities it exposes. A workflow retrieves those catalogues and independently grounds the user's business requirements across domains. The workflow then selects and composes semantic subworkflows. Temporal remains responsible for durable execution and replay; Foundgine supplies the metadata, grounding and validated composition.

The public Open Intent request remains natural-language intent. Callers do not supply domain names, model names, contract versions, integrations or execution plans. Those are discovered from trusted host context and published domain metadata.

## Domain metadata endpoint

Every domain API exposes:

```http
GET /.well-known/foundgine/domain-metadata
```

The response uses `foundgine.intent-domain-metadata.v1`, validated by `services/intent-domain-metadata.v1.schema.json`. The compiler generates one catalogue per semantic domain in `services/intent-domain-metadata.v1.json`.

The catalogue contains:

- every registered semantic model and its version;
- model aliases, normalized weights and original percentage weights;
- public semantic fields and field aliases;
- relationships, targets, cardinalities and relationship aliases;
- integration references (never connection strings or credentials);
- declared mutation-capability metadata;
- services, intent examples, aliases, input/output Evidence references and capabilities;
- versioned Evidence definitions and their typed fields;
- semantic subworkflow metadata, including participating models, services, aliases, examples, capabilities and required claims;
- metadata version and SHA-256 fingerprint.

Alias weights in YAML are integers from 0 to 100. The generated catalogue publishes both `weightPercent` and normalized `weight` from 0.0 to 1.0. An omitted alias weight defaults to 80. Explicit weights override the default. These are lexical relevance weights only; they are not authorization scores and do not grant execution.

The catalogue intentionally excludes physical persistence mappings, provider credentials, private connection details, and authorization policies. It only publishes public semantic fields (the model's semantic/readability rules determine visibility).

## YAML authoring

Models may declare aliases and weights at entity, property and relationship level. Services and Workflows may declare `intent.examples`, `intent.terms` and `intent.aliasWeights`. A host-backed Service that should appear in a domain catalogue declares `spec.domain`; a workflow-backed Service inherits the domains touched by its Workflow.

Example:

```yaml
kind: Service
metadata:
  name: supplier-risk-review
  version: 1.0.0
spec:
  description: Review supplier compliance and fulfilment risk.
  intent:
    examples:
      - Assess supplier risk across certifications and incidents.
    terms: [supplier risk, compliance review]
    aliasWeights:
      supplier risk: 100
      compliance review: 90
  capabilities: [query]
  implementation:
    type: workflow
    workflow: supplier-risk-review
```

A Workflow may declare the same intent metadata. This makes it independently discoverable as a reusable semantic subworkflow, not only through a parent Service.

## Workflow-level lexical grounding

The workflow obtains immutable metadata snapshots through a Temporal activity or another host-owned discovery boundary. The C# Temporal extension now registers a discovery activity backed by the host-configured `FoundgineDomainMetadataCatalog` and `IIntentDomainMetadataClient`. The Java Temporal extension provides the same host-owned catalog and discovery activity boundary; the in-process reference engine can execute it, while a production Java Temporal SDK adapter must implement `discoverDomainMetadata` as an activity and record its return value in workflow history. Neither implementation performs network discovery in replay-sensitive workflow code.

The grounding engine accepts interpreted requirement phrases and ranks Services, Subworkflows and Models from all discovered domain snapshots. Its deterministic score is:

```text
score = 0.40 * weightedEntityOrCapabilityAliasSimilarity
      + 0.15 * intentExampleSimilarity
      + 0.10 * descriptionSimilarity
      + 0.10 * nameSimilarity
      + 0.15 * weightedFieldAliasSimilarity
      + 0.10 * weightedRelationshipAliasSimilarity
```

`weightedEntityOrCapabilityAliasSimilarity`, `weightedFieldAliasSimilarity` and `weightedRelationshipAliasSimilarity` are the best phrase/token similarities multiplied by their respective domain-published normalized alias weights. Field and relationship evidence is available for model candidates; Services and Subworkflows use their own intent aliases and examples. Similarity is deterministic token Jaccard similarity in this baseline implementation. A production semantic/vector provider may add evidence later, but it must preserve provenance and must not bypass domain-published alias weights.

The engine reports the score, evidence breakdown, margin between the top two candidates and one of three states:

- `candidate`: meets the score threshold and has a sufficient lead;
- `ambiguous`: a competing candidate is too close;
- `unmatched`: no candidate reaches the minimum score.

The engine does not dispatch a candidate. Before composition, Foundgine must still validate capability support, Evidence compatibility, model/relationship compatibility, tenant and host context, required claims, version constraints, mutation safety and authorization. Ambiguous or unmatched requirements require clarification or an explicit policy decision; never best-effort execution.

A cross-domain intent is decomposed into requirements. Each requirement is grounded independently, then relationship coherence, required outcomes and dependency constraints determine whether the selected subworkflows form a complete composition. Picking the single highest-scoring domain for the entire intent is incorrect.

## Services, subworkflows and activities

- **Service:** reusable business capability, with natural-language intent, capabilities and Evidence contracts.
- **Subworkflow:** reusable semantic part of a business capability. A compiled Workflow is discoverable as a subworkflow and can span multiple domains.
- **Activity:** concrete integration operation invoked by the subworkflow.

A Service may compose multiple subworkflows; a subworkflow may invoke activities from multiple domain APIs. A workflow is not required to know each domain's database or internal implementation.

## Activity metadata envelope

Every integration activity should return the standard `foundgine.activity-metadata-envelope.v1` envelope, defined by `services/activity-metadata-envelope.v1.schema.json`:

```json
{
  "schema": "foundgine.activity-metadata-envelope.v1",
  "integration": "erp-orders",
  "domain": "ERP",
  "domainMetadata": {
    "fingerprint": "<64-character SHA-256 fingerprint>",
    "metadataVersion": "1.0.0",
    "endpoint": "/.well-known/foundgine/domain-metadata"
  },
  "contracts": {
    "models": [{ "name": "SalesOrder", "version": "v2" }],
    "services": [{ "name": "create-sales-order", "version": "1.0.0" }],
    "subworkflows": []
  },
  "result": { "orderNumber": "SO-1024", "status": "created" },
  "evidence": { "name": "sales-order-result", "version": "1.0.0" }
}
```

The full metadata catalogue is discovered once and referenced by fingerprint in activity results. A process step may declare its host-owned integration identifier. When it does, its activity result must include the metadata envelope; the workflow rejects a missing envelope, mismatched integration/domain, changed fingerprint/version, or model/service/subworkflow/Evidence reference not published in the pinned snapshot. Non-integration process steps remain compatible with older operation handlers. Activities return the exact model/service/subworkflow contracts used, the result and optional typed Evidence.

## Temporal determinism and metadata drift

1. A discovery activity fetches domain catalogues and returns immutable snapshots/fingerprints.
2. The workflow grounds requirements against those snapshots and compiles a composition.
3. The composition, metadata fingerprints, contract versions and Evidence versions are persisted as workflow input/state.
4. Replay consumes the pinned composition and snapshots; it does not fetch current metadata or rerun discovery.
5. A later metadata change is a new planning decision. Existing executions continue with their pinned contract unless an explicit, policy-controlled replan/migration is performed.

This preserves Temporal replay determinism and prevents a deployment from silently changing the meaning of an in-flight workflow.

## Implementation status and boundaries

Implemented in this increment:

- generated domain metadata schema and activity envelope schema;
- compiler generation of per-domain metadata and fingerprints;
- model/property/relationship/service/workflow intent alias weights;
- semantic subworkflow catalogue generation, including cross-domain model references;
- deterministic weighted lexical ranking in the platform compiler runtime, C# Workflow and Java Workflow libraries;
- activity envelope contracts and factories that validate referenced contract names/versions;
- C# Temporal domain API catalog and discovery activity; discovered snapshots are returned as activity results and pinned in workflow history;
- Java domain API catalog and discovery activity boundary, wired into the in-process reference engine;
- integration-bound process steps can require an activity metadata envelope, validated against the discovered domain fingerprint, metadata version and published contract references;
- regression tests for discovery identity, deterministic ordering, integration envelope presence and fingerprint binding;
- SupplyChain example metadata.

Still required before calling this a complete runtime feature:

- ASP.NET Core and Spring endpoint adapters that serve the generated domain metadata artifact at the well-known route;
- dynamic requirement decomposition and subworkflow dependency composition wired to the natural-language intent interpreter;
- migration of existing integration operations to declare their integration identifier and produce the required activity envelope;
- a production Java Temporal SDK adapter that records discovery activity results in workflow history;
- authorization and capability revalidation at dispatch time, plus version-drift/replanning policies;
- full C# build/test validation in an environment with the .NET SDK.
