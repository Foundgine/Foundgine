# Advanced Supply Chain YAML layout

- `definitions/advanced.yaml` is the root document and ordered include list. C# and Java both load it.
- `definitions/assets/supplychain-postgres.yaml` is the shared PostgreSQL asset; both Advanced and YAML-only roots reference the same file. Do not create a local copy.
- `definitions/advanced/models/<model>.yaml` contains semantic model declarations.
- `definitions/advanced/integrations/<model>.yaml` contains model-to-source mappings and operations.
- `definitions/advanced/authorization.yaml` contains the shared role, claim and policy declarations.

- `definitions/workflows/`, `definitions/semantic/`, `definitions/services/` and `definitions/evidence/` contain platform contracts (each declares `apiVersion: foundgine.io/v1`): the `supplier-risk-review` workflow, the supply-chain composition, the two services and their Evidence. They are not listed in `advanced.yaml`; the code generator and the platform tests pick them up by `apiVersion`. Their compiled form is under `codegen/output/supply-chain/platform/`.

To add a model or integration, create its fragment and add it to `definitions/advanced.yaml`. Include order contributes to the contract fingerprint.

Infrastructure such as Redis and KEDA remains with the relevant language sample project, not in this contract directory.
