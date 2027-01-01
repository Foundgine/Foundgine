# Authorization revalidation at dispatch

Foundgine performs a final authorization-evidence check after semantic planning and provider-plan construction, immediately before provider dispatch. The check also runs before a result-cache hit is returned, so a cached result cannot bypass the dispatch authorization boundary.

## Versioned authority contract

For revocation and policy-change detection, the host must:

1. Produce `SemanticAuthorizationEvidence` with both `AuthorizationVersion` and `AuthorizationAuthorityFingerprint` (Java: `authorizationVersion` and `authorizationAuthorityFingerprint`).
2. Configure `ExecutionAuthorizationAuthorityResolver` (Java: `executionAuthorizationAuthorityResolver`) to read the current authority state from a trusted source.
3. Return the current version, fingerprint, and allowed/revoked state for the evidence being checked.

The default revalidator rejects versioned evidence when the current authority state is unavailable, rejects revoked authority, rejects missing fingerprints, and rejects either version or fingerprint mismatches. It also rejects unversioned evidence when a current authority state is supplied, because that evidence cannot be compared to a versioned authority snapshot. Independently, the engine rejects a null result from a configured authority resolver for **all** evidence, including unversioned evidence. Configuring the resolver declares that this execution path requires a fresh decision; returning no state is an authority-source failure, not permission to use the compatibility path.

## Authority-state provenance

The authority state is not synthesized by Foundgine and is not inferred from the semantic model, authorization evidence, plan cache, or provider. The application host supplies `ExecutionAuthorizationAuthorityResolver` (Java: `executionAuthorizationAuthorityResolver`). At dispatch, Foundgine passes the authorization evidence and cancellation token to that resolver and expects a current trusted snapshot containing the authority version, authority fingerprint, and allowed/revoked result. The resolver should read the host's authoritative policy/entitlement store (or a trusted, freshness-bounded cache backed by it) and bind the returned state to the subject/tenant/resource scope represented by the evidence. A resolver that cannot establish current state must return no state or fail; either outcome prevents dispatch when configured. Hosts should not return a stale cached snapshot as current.

## Compatibility limitation

Unversioned evidence with no configured authority resolver remains accepted for compatibility. In that configuration, Foundgine can verify that evidence is bound to the semantic contract, but it cannot detect a policy change or revocation that occurred after the original authorization decision. Hosts requiring dispatch-time revocation guarantees must use versioned evidence and configure the resolver; they must not treat the compatibility path as equivalent protection.

## Dispatch boundary and remaining race

The resolver is called immediately before the final revalidation and provider invocation. A distributed authority can still change in the interval between the resolver read and provider execution. If the application requires strict linearizable revocation, the authority system and provider must share an atomic/transactional dispatch protocol or a provider-enforced fencing token. A read-then-dispatch check alone cannot guarantee zero-time revocation across independent systems.

The warrant revocation path separately brackets provider execution with revocation snapshots and rejects a changed snapshot. That protection does not automatically make an unrelated semantic authorization authority transactional.

## Required host tests

At minimum, test: revoked state; unavailable state for versioned evidence; version mismatch; fingerprint mismatch; missing current fingerprint; contract mismatch; and that the resolver is invoked for every execution, including cache-hit paths.


## Provider-plan provenance (Checkpoint 30)

The provider plan is now bound to a deterministic fingerprint of the complete provider-neutral `ExecutionIR`. The fingerprint includes the recursive operation topology, entity and field identifiers, relationship/connection edges, authorization predicates, aggregate strategy, nested query options, required security invariants, semantic contract fingerprint and authorization fingerprint. The engine checks this provenance again immediately before provider dispatch. A provider plan compiled from a different IR is rejected.

This is a provenance/integrity check, not a proof of physical-plan equivalence. Provider plans remain opaque to the semantic core. A custom provider compiler is still a trusted component and must demonstrate that its SQL or physical instructions preserve the authorized IR without adding semantic capabilities or result channels. Remote providers requiring atomic revocation must additionally enforce a transaction or fencing token at their own boundary.

## SQL physical-plan integrity seal (Checkpoint 31)

The SQL provider now captures a SHA-256 integrity seal when a `SqlPlan` is created.
The canonical input covers the SQL command text, result-column bindings, parameter
bindings (including context paths and types), pagination/cursor metadata, and the
provider authorization predicate records. C# and Java implement the same logical
coverage using platform-native canonical encodings.

`SqlExecutionProvider` verifies the seal before opening/using the database connection
or preparing a statement. A changed SQL command, projection mapping, parameter
binding, pagination shape, or authorization metadata therefore fails closed before
dispatch. The C# record implementation also detects `with`-expression changes to
plan members because the copied seal is checked against the current contents.

This is a **post-compilation tamper-detection control**, not a proof that a compiler
emits SQL semantically equivalent to the Execution IR. It does not establish that
joins/subqueries are authority-preserving, that database views/functions/triggers
cannot widen access, or that result shaping is safe. Provider conformance still
requires dialect-aware SQL analysis and adversarial database-backed tests. The seal
also does not replace transactional/fencing guarantees for remote revocation.

## Result-projection enforcement (Checkpoint 32)

The C# ADO.NET and Java JDBC SQL execution providers now compare the result-set
column labels with the exact `SqlPlan.Columns` projection before materializing any
row. Dispatch fails closed when the result contains an unexpected alias, omits an
expected alias, or contains duplicate/empty aliases; duplicate aliases in the
plan's authorized projection are also rejected. This prevents extra result columns
from being copied into `ExecutionRow.Values` outside the declared projection.

This check is deliberately described as **result-shape enforcement**, not full SQL
semantic equivalence. An arbitrary/custom compiler could still place an unauthorized
expression behind an expected alias, or use a join/subquery whose row set is broader
than the authorized graph. Proving those properties requires dialect-aware SQL
parsing/normalization and database-backed conformance cases. Database views, functions,
row-level security configuration, and transaction/fencing behavior remain part of the
provider deployment's trusted assurance boundary.
