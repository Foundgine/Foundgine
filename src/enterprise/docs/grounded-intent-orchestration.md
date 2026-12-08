# Grounded business intent orchestration (increment)

This increment adds a deterministic catalog-grounding parent workflow to the existing CRM/ERP open-intent stitch path.

## Request path

1. An authenticated host supplies request text, tenant and correlation ID to `GroundedIntentWorkflow`.
2. `GroundingActivitiesImpl` runs as a Temporal local activity. Its immutable `GroundingSnapshot` is recorded in workflow history.
3. `LexicalGrounder` resolves the request against the composed domain vocabularies (`contracts/semantic`) and returns an L0–L8 trace.
4. The Java workflow calls the CRM-owned `foundgine.intent.customer-candidates` activity on the CRM task queue. The activity searches real CRM customer rows with a mandatory tenant predicate and returns only `customerId`, `name`, and `email`.
5. Zero matches return `NO_MATCH`; one match is grounded automatically by its CRM ID; multiple matches return `NEEDS_CLARIFICATION` with the actual candidate snapshot and wait for a workflow signal.
6. `resolve_business_intent` verifies the authenticated tenant, original submitter, write role, workflow state, and membership in the recorded candidate snapshot. A valid signal resumes this same workflow and starts the existing `OpenIntentStitchWorkflow` as its child. CRM and ERP still execute their own read activities and enforce their own tenant and authorization rules.

The model does not choose a domain, task queue, tenant, or caller identity. Tenant and correlation values are trusted host inputs. Catalog grounding is not authorization.

## Current demonstration vocabulary

The domain vocabularies and `composition.v1.json` declare the entities and cross-domain links (see CHECKPOINT-7.md). The `customer-order-fulfilment` concept compiles a five-fragment plan:

- CRM customer lookup
- ERP customer mapping lookup
- open ERP orders
- shipments for all returned order IDs
- invoices for all returned order IDs

The stitcher now supports constrained data-only `$single` and `$map` bindings. `$single` requires exactly one upstream row and fails closed on zero or multiple CRM matches instead of selecting an arbitrary customer. `$map` collects a field from prior fragment rows into a list to collect a field from prior fragment rows into a list. That list is consumed by the existing domain `IN` filter grammar. It is not an expression language. An empty upstream result becomes a deliberately non-matching sentinel so dependent reads return no rows instead of issuing an invalid empty `IN` clause.

## Important limitations (not hidden)

- This is a deterministic demonstration grounder, not a general natural-language parser or an LLM.
- The current invoice model/read grammar exposes invoice facts (`Status`, `DueAt`, `Total`) but does not calculate outstanding balances or prove an invoice is overdue. The response explicitly says so; do not label every issued invoice as outstanding.
- A missing customer name requests clarification without candidates. Customer-name matches use a tenant-scoped partial match against CRM name/email; candidate selection is bound by CRM customer ID, not by model-authored text.
- The CRM `/mcp` endpoint exposes `submit_business_intent` and `resolve_business_intent` when MCP and Temporal are both enabled. The ERP `/mcp` endpoint does not start this workflow.
- Clarification waits for up to 24 hours. Expired workflows reject further selection; a new business-intent submission is required.
- Domain authorization remains in the CRM and ERP read activities. The enterprise catalog is never an authorization grant.

## Tests

`LexicalGrounderTest` covers the Acme grounding path, selected-customer-ID binding, missing-customer clarification, and missing trusted tenant context. `GroundedIntentWorkflowTest` covers zero, one and multiple CRM candidates, valid selection, invalid candidate, foreign tenant/caller, duplicate selection and expiry. `CrmOpenIntentReadTests` covers tenant-scoped CRM candidate search when `CRM_TEST_CONNECTION` is configured; `McpEndpointTests` covers tool exposure, write-role gating and foreign-tenant workflow references. `IntentStitcherTest` covers collection/fan-out bindings and empty upstream results.

Run from the repository root when Maven is available:

```bash
mvn -f temporal/workflows/pom.xml test
```


## Authenticated MCP submission and clarification

When both `Mcp:Enabled` and `Temporal:Enabled` are true, the CRM `/mcp` server exposes
`submit_business_intent` and `resolve_business_intent`.

`submit_business_intent` accepts only `text` (1–4,000 characters). The host obtains `tenantId` and
`sub` from the validated Keycloak principal through `ITenantContext`; neither value is part of the
tool schema. The HTTP trace identifier supplies the correlation ID. The Java workflow request
contains `text`, `tenantId`, `correlationId`, and the authenticated `initiator`. Access tokens and
warrants are never sent to Temporal or stored in workflow history.

The workflow first records the deterministic L0–L8 grounding trace, then invokes the CRM candidate
activity on the CRM task queue. The activity searches customer name/email using the trusted tenant
predicate and returns a bounded snapshot of actual CRM records (`customerId`, `name`, `email`).
The MCP submission returns the current workflow status, question, candidates, trace, and result data.
A single candidate is automatically selected; multiple candidates leave the workflow in
`NEEDS_CLARIFICATION`; zero candidates return `NO_MATCH`.

`resolve_business_intent` accepts `workflowRef`, `customerId`, and an idempotency `requestId`.
It does not accept tenant or caller identity. The host requires `crm.write`, obtains tenant and subject
from Keycloak, checks that the workflow belongs to that tenant and was started by that subject, and
checks that the workflow is still awaiting clarification and the selected ID belongs to its recorded
candidate snapshot. The workflow independently repeats tenant, caller, workflow-reference, state,
and candidate-membership checks when processing the signal. A repeated request ID with the same
candidate is idempotent; reuse with a different candidate is rejected.

The signal resumes the existing `GroundedIntentWorkflow`; it does not start a second independent
stitch operation. The original candidate snapshot and grounding trace remain in workflow state/history.
The workflow then starts the existing `OpenIntentStitchWorkflow` child using the selected CRM customer
ID. External CRM work remains in CRM activities, never in workflow code. Clarification expires after
24 hours. Completed, invalidated, or expired workflows cannot be resolved.

The MCP endpoint retains its `crm.read` policy for discovery and read tools, while the resolution tool
performs its own `crm.write` authorization check. Downstream activities apply their existing domain-side
authorization and tenant scopes: the ERP intent reader uses its tenant-scoped `erp-orchestrator` role,
while the CRM intent reader applies its tenant filter and semantic allowlist. This is service-authorized
cross-domain reading, not delegated per-user role evaluation inside each domain. If per-user ERP role
equivalence is required, it needs a separate delegated-authorization design rather than forwarding the
caller's bearer token. The tools are not advertised when Temporal is disabled. Their input schemas
contain no tenant, subject, role or credential fields.
