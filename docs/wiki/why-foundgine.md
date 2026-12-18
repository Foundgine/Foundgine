# Why Foundgine?

Foundgine provides a configurable semantic and execution boundary for application capabilities. It is intended to solve duplication across conventional application interfaces as well as AI consumers—not to compete only with AI frameworks. Fluent configuration is the primary developer experience in C# and Java. Existing persistence, domain models and interface frameworks can remain; adopt the boundary incrementally where it adds value.


> **For technology leaders:** Foundgine is the semantic execution layer for enterprise applications and AI. It helps teams expose business capabilities through multiple interfaces while keeping business meaning, authorization and execution under application control.

## The problem it addresses

Enterprise systems rarely have just one way to access business data and operations. Employees use applications, services expose REST or GraphQL APIs, integrations connect bounded contexts, and AI agents introduce new callers. As these surfaces grow, teams can end up duplicating:

- business entity and relationship definitions;
- query, validation and mutation behavior;
- authorization, tenant and ownership checks;
- provider-specific execution logic; and
- audit and operational evidence.

That duplication increases maintenance work and creates more places where behavior can drift.

## What Foundgine contributes

Foundgine provides a shared execution path:

1. **Define business meaning** in an application-owned semantic model.
2. **Resolve caller intent** against declared entities, fields and capabilities.
3. **Authorize the resolved operation** using application-controlled identity and policy.
4. **Plan and bind execution** before handing work to a supported provider.
5. **Record evidence** so operations can be inspected and tested.

The core principle is simple: **generated intent is not generated authority**. An AI agent may request an operation; it does not gain permission merely by asking.

## Why it may be better than adding another interface-specific implementation

Foundgine's intended value is not that it replaces every tool in the stack. It is that it can reduce repeated semantic and execution work across supported interfaces while preserving the systems an enterprise already operates.

| Existing investment | Foundgine's role |
|---|---|
| CRM, ERP and domain applications | Keep ownership of business rules and data |
| EF Core, Hibernate/JPA and databases | Continue handling persistence and physical execution |
| REST, GraphQL and MCP | Provide caller and transport surfaces |
| Identity providers and application policy | Remain the source of identity and authority |
| Temporal and other workflow engines | Continue orchestrating long-running processes |
| Agent frameworks | Continue building and running agents |

Foundgine is complementary infrastructure, not a replacement CRM, ERP, ORM, identity provider, workflow engine, API gateway or agent runtime.

## Model your business once. Grow without rewriting it.

Set up your business things (called entities) and how they connect. That becomes the lasting foundation you build on.

`Customer → Order → Product → Supplier` (a Supplier is also called "Vendor" or "Seller")

- **Connections work for you.** Once relationships and their links are set up, requests can follow them from one business thing to another, without new code for each route. Permissions still apply. Supported kinds of requests depend on the data connector.
- **It speaks business, not database.** Foundgine is domain-driven: you describe business ideas with business names and aliases (other names for the same thing). Table and column names are storage details, kept in separate settings. You don't have to design around your database tables.
- **The foundation stays. You add to it.** Add policies and permissions, or another way to connect (such as GraphQL or MCP), without rewriting your business logic. A new kind of connection needs an adapter, a small bridge to Foundgine.
- **Not tied to one kind of storage.** Use the included options, such as SQL, EF Core or JPA/Hibernate. For other storage, such as a document database or an internal service, developers can build a connector (called a provider). Your business ideas stay the same.

When your business itself changes, such as a new entity or rule, you update that part. The foundation does not need to be rebuilt.

(This text was previously shown as a block on the home page; the home page now carries the merged "Build once. Grow further." section instead.)

## Capabilities at a glance (previously on the home page)

The home page now shows one short tile. The fuller list it replaced:

1. **Define once. Reuse everywhere.** Define business concepts, relationships, validation and operations once, and reuse them across applications, APIs, workflows and AI integrations instead of maintaining separate copies.
2. **Generate the repetitive parts.** Declarative definitions produce supported artifacts and cut repetitive mapping, wiring and registration across .NET and Java. Generated output stays reviewable, and developers stay in charge. ([App generator](https://foundgine.io/spec-form/))
3. **Connect systems without centralising.** Coordinate information and multi-step workflows across CRM, ERP, finance and support. Each domain keeps its own data, services, ownership and local controls. ([Customer 360](https://foundgine.io/#main-sample))
4. **Let AI use capabilities, not take control.** Agents express business intent and discover capabilities. Foundgine resolves it into a bounded plan with fewer schema and data tokens. Retrieval can suggest matches; it never grants permission to execute. ([Governed AI](https://foundgine.io/explore/#ai-agents))
5. **Keep rules and permissions yours.** Identity stays with the host application. Configured authorization and validation govern supported APIs, GraphQL, MCP and workflow paths, and an agent cannot grant itself access. ([Security](https://foundgine.io/security/))
6. **Adopt incrementally.** Build on your existing .NET and Java applications, databases, EF Core, JPA, identity providers and workflow infrastructure. Start with one capability and expand.

Capabilities depend on configured providers and integrations. Code generation and AI cost improvements should be evaluated against the specific artifacts, models and workloads in use.

**New in Foundgine 3.4.7: describe the integration, keep execution under your control.** A YAML-driven architecture declares versioned integration domains, model sources, operations, mappings and relationships. It compiles into Foundgine's existing semantic model and metadata registry: no second runtime, and no bypassed authorization. Steps: declare (versioned YAML contract), validate (schema, references and canonical fingerprint), materialize (semantic model and integration metadata), execute safely (host identity, warrants and existing providers). One shared YAML v1 contract for C# and Java connects APIs and databases and stitches parent and child data across sources through declared join keys. Credentials, identity and authorization stay host-owned, and limits fail closed. See the [YAML architecture](https://foundgine.io/architecture/#yaml-driven-configuration) and the [capability wiki](yaml-driven-architecture.md).

**Is it worth it for your business? Measure it.** Try Foundgine on one small but realistic project. Compare before and after: work done more than once, effort needed to make changes, how well security is tested, and running costs. Foundgine does not promise a set percentage of savings for everyone. See [every claim, with its proof](https://foundgine.io/verified/) and the [commercial strategy and measurement model](../PRODUCT-POSITIONING-AND-COMMERCIAL-STRATEGY.md).

## Business value to measure

Potential benefits include less duplicated implementation, fewer places to update when shared semantics change, more consistent enforcement tests, less integration rework and preservation of existing technology investments.

These are hypotheses to validate in each environment—not guaranteed savings or fixed percentage claims. A credible evaluation should measure:

- engineering hours to expose the same capability through multiple interfaces;
- duplicated policy and validation code;
- effort required to change a shared business rule;
- security-test coverage across caller paths;
- operational cost and latency under equivalent workloads; and
- adoption, hosting and ongoing maintenance costs.

For AI-agent workloads, one input to that model is agent token use: work done in the service does not pass through the model's context. The benchmark evidence, with its limits, is in [Agent token economics](agent-token-economics.md).

A practical ROI model is:

`Net annual benefit = development savings + maintenance savings + expected risk-cost reduction − adoption and operating costs`

Use measured baseline and pilot data rather than generic market percentages.

## When Foundgine is a fit

Foundgine is most relevant when an organisation has multiple applications or bounded contexts, several interfaces exposing overlapping business capabilities, growing AI-agent access requirements, duplicated authorization or query logic, or a need to add capabilities without replacing existing persistence technology.

It may be unnecessary for a small application with one interface, simple policies and little duplication.

## Explore the implementation

- [Core concepts](core-concepts.md)
- [Semantic model and metadata](semantic-model.md)
- [Planning and execution](planning-execution.md)
- [Authorization and security](authorization-security.md)
- [AI agents and MCP](agents-mcp.md)
- [Cross-language implementation map](implementation-map.md)
- [Product positioning and commercial strategy](../PRODUCT-POSITIONING-AND-COMMERCIAL-STRATEGY.md)
