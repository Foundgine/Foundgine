# Temporal worker implementation checkpoint

## Implemented in this increment

- Java Temporal registration now accepts the shared `FoundgineYamlFederationPlan`, selects a workflow by exact name/version, and retains only a host-owned operation binding resolver.
- Added a Java plan mapper from `IntentComposition.Plan` into the generic Temporal process contract. It validates declared domains, metadata fingerprints, step kinds, dependency ordering, workflow limits, and identity-anchor coverage.
- Added federated start parity to `FoundgineWorkflowStarter`, including deterministic tenant/process/business-key workflow IDs and the same duplicate-start behavior as the C# host.
- Extended process/step/activity contracts to carry grounded domain provenance, required claims, dependencies, integration identity, federation identity anchors, and output projection metadata to activities.
- Added metadata snapshot validation before execution and domain-owner validation for integration activity metadata.
- Added deterministic identity stitching from YAML identity anchors, including intersect/union/merge behavior, duplicate identity rejection, capability-envelope validation, and output projection.
- Aligned Temporal retry policy construction, start-to-close timeout, cancellation-token propagation, detached compensation, and non-retryable activity failure translation.
- Added Java mapper/stitcher tests and included Java Temporal modules in the federation Temporal CI workflow.

## Remaining parity work

- Add a single shared lifecycle conformance fixture consumed by both C# and Java tests for approval, retry exhaustion, cancellation, failure, and compensation outcomes.
- Add Java SDK integration tests for workflow replay, query/signal behavior, and deterministic workflow identity against a live Temporal test environment.
- Add a live Java Temporal worker execution to the Customer360 end-to-end workflow; the current end-to-end script still runs the C# Temporal host with Java Finance as a domain service.
- Verify exact Temporal SDK 1.41.1 compilation and run the Java Maven reactor on the repository JDK 27 toolchain.

## Verification

- Source-level review and structural checks were performed for the changed Java contracts, mapper, workflow, activity bridge, and CI configuration.
- A Maven/JDK build was not run in this environment: the available runtime is JDK 21, the repository targets JDK 27, and Maven is not installed.
- Do not treat the implementation as build-verified until the Java Temporal CI job passes.
