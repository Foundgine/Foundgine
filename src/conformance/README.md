# Foundgine cross-language conformance

This directory contains shared fixtures used to compare the .NET and Java implementations. A fixture defines inputs and expected results; it does not prove that either runtime passed the corresponding test. Check the actual test run and runtime/database environment before making a conformance claim.

## Fixture index

| File | Contract | Generator / maintenance | Consumers |
|---|---|---|---|
| `access-verifier-vectors.json` | Neutral access verifier: which access descriptions the host gate approves for one authorized read, with shared reason codes | `tools/generate_access_verifier_vectors.py` | C# `AccessVerifierConformanceTests`; Java `AccessVerifierConformanceTest` |
| `access-kit-scenarios.json` | Access conformance kit: the in-memory inspector and a test-only document adapter against one authority, faithful and altered artifacts | `tools/generate_access_kit_scenarios.py` | C# `AccessKitTests`; Java `AccessKitTest` |
| `approval-envelope-vectors.json` | Approval payload envelope v1: deterministic seal/open cases, malformed envelopes and authentication failures | `tools/generate_approval_envelope_vectors.py` | C# `ApprovalPayloadEnvelopeConformanceTests`; Java `ApprovalPayloadEnvelopeConformanceTest` |
| `delegation-scenarios.json` | Warrant attenuation and delegation-chain validation; 32 scenarios with expected exception text and digests | `tools/generate_delegation_scenarios.py` | C# and Java `WarrantDelegationConformance*` tests |
| `intent-handler-base-scenarios.json` | Template intent handler `foundgine-intent-handler-base-v1`: which methods a base handler reaches for each operation, fail-closed mutations, absent callers and the fixed, caller-safe results of the default failure classification | Hand-maintained fixture; no generator | C# `FoundgineIntentHandlerBaseTests`; Java `FoundgineIntentHandlerBaseTest` |
| `intent-hook-lifecycle-scenarios.json` | Domain API intent hooks `foundgine-intent-boundary-hooks-lifecycle-v1`: order of the before hook, the intent and the after hook for reads and mutations; rejection, a hook returning success, throwing before hook, failing handler, failing after hook and an absent caller | Hand-maintained fixture; no generator | C# `FoundgineIntentBoundaryHooksLifecycleConformanceTests`; Java `FoundgineIntentBoundaryHooksLifecycleConformanceTest` |
| `mcp-approval-token-golden.json` | Fixed `fgmcp1` RSA-SHA256 approval-token interoperability vector | Maintained as a fixed golden fixture; do not casually regenerate the key or token | C# MCP approval-token/key-rotation tests; Java `McpApprovalTokenInteropTest` and key-rotation tests |
| `mcp-session-scenarios.json` | MCP session creation, expiry, capacity and lifecycle behavior | `tools/generate_mcp_session_scenarios.py` | C# and Java `McpSessionConformance*` tests |
| `mcp-sse-scenarios.json` | MCP SSE replay-buffer ids, replay windows, eviction and live subscription behavior; its frame vectors also drive the client SSE parsers | `tools/generate_mcp_sse_scenarios.py` | C# and Java `McpSseConformance*` tests; TypeScript SDK (`src/typescript/test/sdk.test.mjs`), Python SDK (`src/python/tests/test_conformance.py`), WASM SDK (`src/wasm/tests/sse_conformance.rs`, `src/wasm/test/sse.test.mjs`) |
| `mcp-sse-transport-scenarios.json` | MCP SSE transport gate/status and per-owner/global limits | Shared fixture; no generator is currently checked in | C# and Java `McpSseTransportConformance*` tests; Python SDK (`src/python/tests/test_conformance.py`) |
| `mutation-ledger-journal.jsonl`, `mutation-ledger-scenarios.json` | Mutation execution ledger journal `foundgine-mutation-ledger-v1`: byte-for-byte record round trip, latest-version-wins reading, unresolved records, torn tail ignored, corrupt line fails closed | `tools/generate_mutation_ledger_journal.py` | Java `MutationLedgerConformanceTest`, C# `MutationLedgerConformanceTests` |
| `result-cache-invalidation.json` | Result-cache invalidation outbox payload `foundgine-result-cache-invalidation-v1`: byte-exact canonical JSON, accepted-on-read variants, rejected payloads | Hand-maintained fixture; no generator | C# `ResultCacheInvalidationTests`; Java `ResultCacheInvalidationTest` |
| `semantic-query-vectors.json` | Fluent `SemanticQuery` builder operations and canonical rendering | `tools/generate_semantic_query_vectors.py` | C# and Java `SemanticQueryConformance*` tests |
| `semantic-grounding-evaluation.json` | Hand-labelled semantic grounding cases covering role paths, multi-occurrence preservation, ambiguity, duplicate candidates, authorization denial, stale authorization, and lexical near-matches | Hand-maintained evaluation fixture; `tools/evaluate_semantic_grounding.py` scores recorded runtime observations | Runtime adapters must export observations using stable occurrence identities; no runtime consumer is currently wired |
| `sql-forged-plan-vectors.json` | SQL read plans: only the compiler's own unchanged plan is accepted; hand-built plans and changed collection values are refused with shared reason codes | Hand-maintained fixture; no generator | C# `SqlForgedPlanConformanceTests`; Java `SqlForgedPlanConformanceTest` |
| `tenant-first-gate-scenarios.json` | Tenant/subject gate expectations for request paths that could otherwise reveal schema names | Shared scenario file; no generator is currently checked in | Python source-contract check plus mirrored C# `TenantFirstGateTests` and Java `TenantFirstGateParityTest` |
| `warrant-canonicalization.json` | Canonical warrant bytes and digest (`warrant-canonical-form-v1`) | `tools/generate_warrant_vectors.py` | C# and Java `WarrantCanonicalizationConformance*` tests |
| `warrant-signatures.json` | Deterministic RSA PKCS#1 v1.5/SHA-256 signatures and verification cases | `tools/generate_signature_vectors.py` | C# and Java `WarrantSignatureConformance*` tests |

The tenant-first runtime tests currently mirror the scenario names and expectations in code; they do not load the JSON directly. The Python contract test checks that both runtimes contain the corresponding cases. Do not describe this as a fully data-driven test harness.

## Running the consumer tests

Run the language suites from the repository root:

```bash
dotnet test src/csharp/Foundgine.sln
(cd src/java && mvn -U test)
```

These are broad suite commands, not proof that every fixture is exercised in every run. Database-gated tests require their documented connection settings; see [`docs/POSTGRES-E2E.md`](../../docs/POSTGRES-E2E.md) for the C# PostgreSQL gates and [`src/java/BUILDING.md`](../java/BUILDING.md) for Java build and integration-test settings.

## Regenerating fixtures

For generated fixtures, change the generator and regenerate the JSON. Do not edit generated vectors by hand. The signature generator reuses the checked-in test keys unless `FOUNDGINE_REGENERATE_KEYS=1` is set. Those private keys are test-only; rotating them changes the golden signatures and requires a deliberate cross-runtime update.

Run generators from the repository root. The approval-envelope and signature generators require the Python `cryptography` package. Generators that write to standard output need explicit redirection; the signature generator must write to a temporary file because it reads the existing fixture to reuse its test keys:

```bash
python3 -m pip install cryptography
python3 src/conformance/tools/generate_approval_envelope_vectors.py > src/conformance/approval-envelope-vectors.json
python3 src/conformance/tools/generate_delegation_scenarios.py > src/conformance/delegation-scenarios.json
python3 src/conformance/tools/generate_mcp_session_scenarios.py
python3 src/conformance/tools/generate_mcp_sse_scenarios.py
python3 src/conformance/tools/generate_semantic_query_vectors.py
python3 src/conformance/tools/generate_warrant_vectors.py > src/conformance/warrant-canonicalization.json
python3 src/conformance/tools/generate_signature_vectors.py > src/conformance/warrant-signatures.json.tmp
mv src/conformance/warrant-signatures.json.tmp src/conformance/warrant-signatures.json
```

The fixed `mcp-approval-token-golden.json` is an interoperability fixture rather than output from one of the checked-in generators. Treat its key and token as test data, not production credentials.

## Warrant canonical form v1

- UTF-8, no whitespace, property order exactly as in the vectors.
- Strings: escape only `"` `\` `\n` `\r` `\t` `\b` `\f` and other C0 controls as `\u00xx` (lowercase hex). Everything else (non-ASCII, astral characters, `+ & < > '`, DEL) is emitted raw. Unpaired surrogates are an error.
- Ordering: UTF-16 code units (.NET `StringComparer.Ordinal`, Java `String.compareTo`), *not* code points. Grants sort by capability, operation, then scopes joined with U+001F. List fields are blank-filtered, de-duplicated and sorted; `delegationPath` keeps its order.
- Timestamps: UTC, `yyyy-MM-ddTHH:mm:ss.fffffffZ` (seven digits, literal `Z`).
- `maxResults` is a plain integer; `maxAmount` is the plain decimal with its scale preserved (`100.50` stays `100.50`). Absent values are `null`.

## Resolved divergences and notes

- Time precision: resolved. Java `SecurityWarrant` truncates `issuedAt`/`expiresAt` to 100 ns on construction (the canonical resolution and .NET tick size), so digests and comparisons agree. Unit-tested in Java only.
- Blank strings: resolved. Both runtimes use one explicit rule (`WarrantText`): empty, or only U+0009-U+000D and U+0020. Other Unicode spaces (U+00A0, U+2003, U+0085, U+001C...) are kept as real values. Previously .NET dropped NBSP-only and Java dropped U+001C-U+001F-only scope strings. Covered by a vector. Only grant/constraint normalization uses it; validation checks elsewhere (trust stores, replay store) still use the platform predicate.
- Digests of existing C# warrants whose strings contained `+ & < > ' ` or non-ASCII characters change, because the old C# serializer escaped them as `\uXXXX`. Re-issue such warrants; warrants with plain ASCII values are unaffected.

## Semantic grounding evaluation

`semantic-grounding-evaluation.json` is a labelled evaluation set, not a runtime conformance claim. Each observation must include the scenario `id`, actual `action` (`commit`, `clarify`, or `deny`), `meaning` when committed, and stable `selected_occurrences`. Clarification observations also include `clarification_choices`. Occurrence IDs must identify the complete relationship path plus field, not just a field name or field ID: `billing.city` and `shipping.city` are distinct occurrences.

Run the scorer against a JSON file exported by a runtime adapter:

```bash
python3 src/conformance/tools/evaluate_semantic_grounding.py observed-results.json --output grounding-report.json
```

The report separates unevaluated cases from failures and reports case pass rate, wrong-commitment count/rate, complete correct commitments, clarification recall, and unnecessary clarification count. The scorer exits with status 2 when any wrong commitment is observed. A runtime adapter is still required to produce observations; this repository currently provides the fixture and scoring contract, not an end-to-end evaluator wired into either runtime.

### Confidence calibration (optional observation fields)

`interpretation_score` is a heuristic ranking score and must not be exported as a probability. If a runtime adapter has an independently calibrated probability for a committed interpretation, it may additionally export `calibrated_probability` (0–1) and `commit_correct` (boolean, assigned from the labelled outcome). The scorer then reports Brier score and expected calibration error (ECE), with ten equal-width probability bins by default. Rows without both fields are omitted; malformed rows are counted as invalid. Do not claim calibration from ranking scores, synthetic observations, or a small unrepresentative sample. Calibration must be fitted on a separate training set and assessed on held-out, representative labelled data.
