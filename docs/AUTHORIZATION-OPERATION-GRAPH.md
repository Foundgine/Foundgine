# Authorization over the semantic operation graph

## Security boundary

Foundgine authorizes the canonical semantic operation before provider planning. A read operation is a tree of semantic nodes: each node identifies an entity, selected and required fields, its incoming relationship or connection, nested selections, query options and conditional authorization predicate. The operation graph is a provider-neutral representation of that complete tree.

Authorization is applied recursively. The root entity must be allowed. A denied nested entity or relationship removes that subtree; query predicates and ordering are checked for readable fields and traversable relationships because they can disclose information through row counts, ordering or membership even when a field is not returned. Unsupported query expressions fail closed.

Authorization evidence is bound to the semantic contract fingerprint and the canonical authorized operation. Planning carries that evidence in `SemanticPlanAuthorizationBinding`; transformations must preserve the binding and provide a valid rewrite proof. Execution boundaries compare the plan binding with the evidence supplied for execution.

## Complete-graph coverage

| Operation element | Semantic authorization treatment |
|---|---|
| Root entity | Required read access; denial rejects the operation |
| Nested entity | Read access evaluated recursively; denied subtree removed |
| Selected fields | Each field checked independently; denied fields omitted |
| Required fields | Retained in the canonical node for internal query dependencies; query predicates/order fields are separately checked |
| Relationship traversal | Relationship access and target entity access checked |
| Connection traversal | Preserved as an explicit graph edge; host/provider policy must ensure its connection mapping cannot introduce additional semantic authority |
| Nested selections | Recursively authorized as child nodes |
| Filters | Fields, relationship traversals and aggregate paths checked recursively |
| Ordering | Every field and relationship path checked |
| Limit, offset and cursor | Preserved as node query options and included in operation evidence; these controls do not independently grant access |
| Conditional node authorization | Combined with entity, field and relationship decisions |

All nodes retain their `QueryOptions` when converted to and from `SemanticOperationGraph`. This is necessary: dropping child query options would make graph evidence incomplete and could erase nested filters, ordering or pagination. The C# and Java graph implementations now preserve these values, and regression tests assert round-trip preservation and fingerprint sensitivity to nested query-option changes.

## Provider-generated operations

Provider plans may expand a semantic operation into joins, subqueries, projections, aliases, batching and other physical instructions. Those are implementation details, not new business capabilities. A provider compiler must be a semantics-preserving lowering of the already-authorized plan; it must not introduce new entities, fields, relationship traversals, predicates or result channels that were not represented and authorized in the semantic operation.

The semantic authorization fingerprint alone does not prove that arbitrary provider-generated SQL or another provider plan is semantics-preserving. Foundgine now fingerprints the complete provider-neutral `ExecutionIR` (including nested query options) when a provider plan is bound, then checks that fingerprint again at the final engine dispatch boundary. This detects detachment or substitution of a provider plan relative to the exact IR that was compiled. It still does not inspect opaque provider instructions or prove that a custom compiler lowered the IR correctly. That guarantee depends on the trusted provider compiler and provider-specific security controls. Custom providers must not treat the presence of an authorization binding as permission to append operations. A provider that needs additional semantic data must have that requirement represented in the semantic contract and operation before authorization.

## Dispatch-time freshness and distributed providers

Contract binding and authority freshness are separate checks. `SemanticExecutionAuthorizationRevalidator` verifies the contract fingerprint and, when versioned authority evidence is used, requires a current authority state whose version and fingerprint match and whose decision remains allowed. Compatibility behavior still permits unversioned evidence when no authority resolver is configured; such a host cannot detect a policy revocation after the original decision. Hosts that require dispatch-time revocation guarantees must provide versioned evidence and a current authority resolver.

There remains a race between checking authority and dispatching work to an independent provider. A resolver check is not an atomic commit with a remote provider. Strict zero-time revocation requires a transactional authorization/dispatch boundary, provider-enforced fencing token, or equivalent protocol that makes stale authorization impossible to consume.

## Distinguishing three kinds of ambiguity

- **Structural ambiguity** exists when the request maps to multiple valid semantic paths or meanings, such as a generic `City` when both Billing City and Shipping City exist. The resolver should preserve the competing interpretations and request clarification rather than commit based only on rank.
- **Business-definition ambiguity** exists when the business vocabulary or contract does not define what a term means, which role applies, or which relationship is intended. This is not resolved by retrieval ranking; the host must clarify or improve the semantic definitions.
- **Authorization denial** is not ambiguity. A meaning may be clear and structurally valid but still be unavailable to the caller. Authorization occurs after semantic resolution and must not be inferred from candidate retrieval, confidence, model output or caller-supplied claims.

Interpretation and retrieval scores are ranking signals, not probabilities. They must not be displayed as calibrated confidence. Calibration metrics are meaningful only when an explicitly supplied, independently labelled probability is available.

## Evaluation expectations and current verification

The shared fixture `src/conformance/semantic-grounding-evaluation.json` covers single-role and multi-role city requests, order reversal, ambiguous roles, duplicate retrieval hits, unauthorized meanings, missing fields and conversion-loss cases. The evaluator reports wrong commitments, clarification recall and missed clarifications, unnecessary clarifications, and explicit grounding-to-conversion occurrence mismatches. Probability calibration is evaluated only for observations that provide `calibrated_probability` and a boolean correctness label.

The current C# role-grounding regression tests verify that both named city paths survive grounding in either phrase order and declaration order. They verify the resulting read-intent selection tree, not a complete provider-backed execution. The evaluation fixture also specifies the expected occurrences after conversion, but full grounding-to-compiled-plan-to-provider-execution verification remains a separate integration requirement. Do not claim that end-to-end multi-intent execution is verified until a test executes both branches and asserts both result paths.

## Host configuration checklist

1. Register the immutable semantic contract used for resolution and planning.
2. Authorize the complete canonical operation, including nested selections and query options.
3. Carry the resulting evidence into the semantic plan and reject missing or mismatched bindings at execution.
4. For revocation freshness, issue versioned evidence and configure a current authority resolver.
5. Ensure custom providers only lower authorized semantic plans and cannot add semantic operations.
6. Preserve the execution-IR fingerprint when caching or transporting provider plans; reject plans whose fingerprint does not match the dispatch IR.
7. Treat provider compilers as trusted semantic-lowering components and test generated SQL/physical plans against the authorized IR, including joins, subqueries, batching and result shaping.
8. For remote dispatch with strict revocation requirements, use transactional or fencing-token enforcement at the provider boundary.
9. Run the C# and Java parity tests and provider-specific integration tests for each supported provider.

### Physical SQL plan integrity

Checkpoint 31 adds a provider-local integrity seal to SQL plans. The seal binds the
compiled SQL text to its projection/result bindings, parameter definitions, pagination
metadata, and authorization predicate records. Dispatch checks this seal before any
SQL statement is prepared. This detects post-compilation plan tampering; it is not a
semantic-equivalence proof for SQL emitted by a custom provider compiler.
