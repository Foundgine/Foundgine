# Supply chain YAML layout

- `../supply-chain.yaml`: domain settings and the `include:` list. C# and Java both load it.
- `assets/<database>.yaml`: one file per database.
- `models/<model>.yaml`: one file per model, or `<model>.v2.yaml` per version.

To add a model or database, create its file and add it to the `include:` list. Order changes the fingerprint.
A model selects its database with `integration.db.connectionRef: <asset id>`.

Infrastructure such as Redis (`../docker-compose.yml`) and KEDA (`../deploy/keda/`) is configured outside this contract.
