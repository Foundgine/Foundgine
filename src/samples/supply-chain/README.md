# Advanced Supply Chain YAML layout

- `definitions/supply-chain/advanced.yaml` is the root document and ordered include list. C# and Java both load it.
- `definitions/supply-chain/assets/supplychain-postgres.yaml` is the shared PostgreSQL asset; both Advanced and YAML-only roots reference the same file. Do not create a local copy.
- `definitions/supply-chain/advanced/models/<model>.yaml` contains semantic model declarations.
- `definitions/supply-chain/advanced/integrations/<model>.yaml` contains model-to-source mappings and operations.
- `definitions/supply-chain/advanced/authorization.yaml` contains the shared role, claim and policy declarations.

To add a model or integration, create its fragment and add it to `definitions/supply-chain/advanced.yaml`. Include order contributes to the contract fingerprint.

Infrastructure such as Redis and KEDA remains with the relevant language sample project, not in this contract directory.
