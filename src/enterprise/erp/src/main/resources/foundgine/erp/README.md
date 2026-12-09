# ERP YAML layout (generated)

Generated from `erp/definition/*.yaml` by `scripts/compile-enterprise-yaml.py`. Do not edit; change the definition and regenerate.

- `../erp.yaml`: domain settings and the `include:` list. The host loads only this root.
- `assets/<database>.yaml`: one file per database; `connectionStringRef` is a name the host resolves.
- `models/<model>.yaml`: one file per model (the contract).
- `integrations/<model>.yaml`: one file per model binding it to its provider (`db.connectionRef` names an asset).

Order in the include list changes the canonical fingerprint.
