#!/usr/bin/env python3
"""Compile the canonical CRM/ERP YAML definitions into deterministic artifacts.

Authoring source: crm/definition/*.yaml and erp/definition/*.yaml.
Generated output: Foundgine YAML (pure models plus db integrations) read by the CRM and ERP Foundgine loaders (workflow artifacts:
workflow-codegen/generate.py). The compiler validates every definition file; runtime business handlers remain host code
until each workflow is migrated to the plan interpreter.
"""
from pathlib import Path
import argparse
import re
import sys
import yaml

sys.path.insert(0, str(Path(__file__).resolve().parent / 'workflow-codegen'))
import planio  # noqa: E402

ROOT = Path(__file__).resolve().parent.parent
DOMAINS = {name: ROOT / name / 'definition' for name in ('crm', 'erp')}
CANONICAL_TYPES = {'bool': 'boolean', 'guid': 'uuid'}  # authoring aliases; the contract only knows the canonical names
ASSET_KINDS = {'postgres', 'sqlserver'}
PROPERTY_TYPES = {'string', 'bool', 'boolean', 'int16', 'int32', 'int64', 'decimal', 'datetime', 'date', 'guid'}


def load(path):
    try:
        value = yaml.safe_load(path.read_text(encoding='utf-8'))
    except Exception as exc:
        raise SystemExit(f'{path.relative_to(ROOT)}: {exc}')
    if not isinstance(value, dict):
        raise SystemExit(f'{path.relative_to(ROOT)}: expected YAML mapping')
    return value


def require_schema(name, label, doc):
    expected = 3 if label == 'workflows' else 1
    if doc.get('schemaVersion') != expected:
        raise SystemExit(f'{name}/{label}.yaml: schemaVersion must be {expected}')


def compile_domain(name, directory):
    docs = {key: load(directory / f'{key}.yaml') for key in
            ('domain', 'entities', 'relationships', 'aliases', 'persistence', 'authorization', 'integrations')}
    # Workflow plans use a root file plus an include list; generate.py in workflow-codegen/ owns their validation and artifacts.
    docs['workflows'] = planio.load_root(directory / 'workflows.yaml')[0]
    for key, doc in docs.items():
        require_schema(name, key, doc)

    domain = docs['domain'].get('domain') or {}
    if not domain.get('name') or not domain.get('namespace'):
        raise SystemExit(f'{name}/domain.yaml: domain.name and domain.namespace are required')

    models = docs['entities'].get('entities') or []
    names = [m.get('name') for m in models]
    if not names or len(names) != len(set(names)) or any(not n for n in names):
        raise SystemExit(f'{name}/entities.yaml: missing or duplicate entity names')
    known = set(names)
    persistence = docs['persistence'].get('mappings', {})
    assets = docs['persistence'].get('assets') or []
    asset_ids = set()
    for asset in assets:
        if not isinstance(asset, dict) or set(asset) != {'id', 'kind', 'connectionStringRef'}:
            raise SystemExit(f'{name}/persistence.yaml: each asset requires exactly id, kind and connectionStringRef')
        if asset['kind'] not in ASSET_KINDS:
            raise SystemExit(f'{name}/persistence.yaml: asset {asset["id"]} has unsupported kind {asset["kind"]!r}')
        if not re.fullmatch(r'secrets/[A-Za-z0-9._/-]+', str(asset['connectionStringRef'])):
            raise SystemExit(f'{name}/persistence.yaml: asset {asset["id"]} connectionStringRef must be a secrets/ reference, never a connection string')
        if asset['id'] in asset_ids:
            raise SystemExit(f'{name}/persistence.yaml: duplicate asset id {asset["id"]}')
        asset_ids.add(asset['id'])
    if not assets:
        raise SystemExit(f'{name}/persistence.yaml: at least one database asset is required')
    aliases = docs['aliases'].get('aliases', {})
    relationships = docs['relationships'].get('relationships', {})
    authorization = docs['authorization']

    out = []
    integrations = []
    for model in models:
        entity = model['name']
        props = model.get('properties') or []
        prop_names = [p.get('name') for p in props]
        if not props or len(prop_names) != len(set(prop_names)) or any(not p for p in prop_names):
            raise SystemExit(f'{name}.{entity}: missing or duplicate property names')
        for prop in props:
            typ = str(prop.get('type', '')).lower()
            if typ not in PROPERTY_TYPES:
                raise SystemExit(f'{name}.{entity}.{prop["name"]}: unsupported type {typ!r}')
        entity_relationships = relationships.get(entity, [])
        for rel in entity_relationships:
            if rel.get('target') not in known:
                raise SystemExit(f'{name}.{entity}.{rel.get("name")}: unknown target {rel.get("target")}')
            if rel.get('cardinality') not in ('one', 'many'):
                raise SystemExit(f'{name}.{entity}.{rel.get("name")}: invalid cardinality')
            if rel.get('sourceProperty') not in prop_names:
                raise SystemExit(f'{name}.{entity}.{rel.get("name")}: unknown sourceProperty {rel.get("sourceProperty")}')
            target_props = {p['name'] for p in next(m for m in models if m['name'] == rel['target']).get('properties', [])}
            if rel.get('targetProperty') not in target_props:
                raise SystemExit(f'{name}.{entity}.{rel.get("name")}: unknown targetProperty {rel.get("targetProperty")} on {rel["target"]}')
        if entity not in persistence:
            raise SystemExit(f'{name}/persistence.yaml: missing mapping for {entity}')
        mapping = persistence[entity]
        if not all(mapping.get(k) for k in ('connectionRef', 'schema', 'table')):
            raise SystemExit(f'{name}/persistence.yaml: {entity} requires connectionRef, schema and table')
        if mapping['connectionRef'] not in asset_ids:
            raise SystemExit(f'{name}/persistence.yaml: {entity} connectionRef {mapping["connectionRef"]!r} is not a declared asset')
        semantic = {'relationships': entity_relationships}
        if entity in aliases:
            semantic['aliasWeights'] = aliases[entity]
        rendered_model = {k: v for k, v in model.items() if k not in ('classification', 'integration', 'hooks')}
        rendered_model['properties'] = [{**prop, 'type': CANONICAL_TYPES.get(str(prop['type']).lower(), str(prop['type']).lower())} for prop in props]
        rendered_model['semantic'] = semantic
        if model.get('semantic', True):
            out.append(rendered_model)
            version = str(model.get('version', 'v1'))
            kebab = re.sub(r'(?<=[a-z0-9])(?=[A-Z])', '-', entity).lower()
            integrations.append({'id': f'{kebab}-{version.lower()}-db', 'kind': 'db',
                                 'model': f'{entity}@{version}', 'db': dict(mapping)})

    # Authorization is canonical YAML now: every grant must reference a declared entity and field.
    roles = authorization.get('roles') or {}
    if not isinstance(roles, dict):
        raise SystemExit(f'{name}/authorization.yaml: roles must be a mapping')
    model_by_name = {model['name']: model for model in models}
    for role, role_doc in roles.items():
        if not isinstance(role_doc, dict):
            raise SystemExit(f'{name}/authorization.yaml: role {role} must be a mapping')
        for granted_entity, grant in (role_doc.get('read') or {}).items():
            if granted_entity not in known:
                raise SystemExit(f'{name}/authorization.yaml: role {role} references unknown entity {granted_entity}')
            if not isinstance(grant, dict) or not grant.get('rowFilter'):
                raise SystemExit(f'{name}/authorization.yaml: role {role} grant {granted_entity} requires rowFilter')
            valid_props = {prop['name'] for prop in model_by_name[granted_entity].get('properties', [])}
            unknown = set(grant.get('excludeFields', [])) - valid_props
            if unknown:
                raise SystemExit(f'{name}/authorization.yaml: role {role} grant {granted_entity} excludes unknown fields {sorted(unknown)}')

    workflow_names = set()
    for workflow in docs['workflows'].get('workflows', []):
        wf_name = workflow.get('name')
        if not wf_name or wf_name in workflow_names:
            raise SystemExit(f'{name}/workflows.yaml: missing or duplicate workflow name {wf_name!r}')
        workflow_names.add(wf_name)

    compiled = {
        'schemaVersion': 1,
        'domain': {k: v for k, v in domain.items() if k != 'schemaVersion'},
        'assets': assets,
        'models': out,
        'integrations': integrations,
    }
    return compiled, docs


def dump(value):
    return yaml.safe_dump(value, sort_keys=False, allow_unicode=True)


def kebab(entity):
    return re.sub(r'(?<=[a-z0-9])(?=[A-Z])', '-', entity).lower()


def render_tree(name, compiled, root_file, folder):
    """One root file (domain + ordered include list) and one file per database, model and integration.

    Layout mirrors the Advanced Supply Chain sample: <root>.yaml, <folder>/assets, <folder>/models, <folder>/integrations.
    Include order is part of the canonical fingerprint, so it is fixed here: assets, models, integrations.
    """
    header = f'# GENERATED from {name}/definition/*.yaml. DO NOT EDIT.\n'
    files, include = {}, []

    def add(kind, stem, text):
        relative = f'{folder}/{kind}/{stem}.yaml'
        if relative in files:
            raise SystemExit(f'{name}: duplicate generated file {relative}')
        files[relative] = text
        include.append(relative)

    for asset in compiled['assets']:
        add('assets', asset['id'], header + '# One file per database. Integrations point here with db.connectionRef.\n'
            + dump({'assets': [asset]}))
    for model in compiled['models']:
        add('models', kebab(model['name']), header + dump({'models': [model]}))
    for integration in compiled['integrations']:
        model_name = integration['model'].split('@')[0]
        add('integrations', kebab(model_name), header + f'# Binds {integration["model"]} to a provider. The model file is the contract; this file is the integration.\n'
            + dump({'integrations': [integration]}))

    root = {'schemaVersion': compiled['schemaVersion'], 'domain': compiled['domain'], 'include': include}
    files[root_file] = (header + f'# Root file: domain settings and the ordered include list. One file per database under {folder}/assets/,\n'
                        f'# one per model under {folder}/models/ and one per integration under {folder}/integrations/.\n'
                        '# To add a model: create its model file and its integration file, then add both to the include list. Order is part of the fingerprint.\n'
                        + dump(root))
    files[f'{folder}/README.md'] = (
        f'# {name.upper()} YAML layout (generated)\n\n'
        f'Generated from `{name}/definition/*.yaml` by `scripts/compile-enterprise-yaml.py`. Do not edit; change the definition and regenerate.\n\n'
        f'- `../{root_file.split("/")[-1]}`: domain settings and the `include:` list. The host loads only this root.\n'
        '- `assets/<database>.yaml`: one file per database; `connectionStringRef` is a name the host resolves.\n'
        '- `models/<model>.yaml`: one file per model (the contract).\n'
        '- `integrations/<model>.yaml`: one file per model binding it to its provider (`db.connectionRef` names an asset).\n\n'
        'Order in the include list changes the canonical fingerprint.\n')
    return files


def write_or_check(base, files, folder, check):
    """Writes (or verifies) every generated file and removes (or reports) stale files inside the generated folder."""
    ok = True
    for relative in sorted(files):
        path = base / relative
        content = files[relative]
        if check:
            if not path.exists() or path.read_text(encoding='utf-8') != content:
                print(f'DRIFT {path.relative_to(ROOT)}')
                ok = False
        else:
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_text(content, encoding='utf-8', newline='\n')
    generated_dir = base / folder
    if generated_dir.is_dir():
        for existing in sorted(p for p in generated_dir.rglob('*') if p.is_file()):
            relative = existing.relative_to(base).as_posix()
            if relative not in files:
                if check:
                    print(f'STALE {existing.relative_to(ROOT)}')
                    ok = False
                else:
                    existing.unlink()
                    print(f'REMOVE {existing.relative_to(ROOT)}')
    print(f'{("OK   " if ok else "FAIL ") if check else "WRITE"} {folder} ({len(files)} files)')
    return ok


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--check', action='store_true')
    args = parser.parse_args()
    outputs = {
        'crm': (ROOT / 'crm/src/Crm.Api/Configuration', 'crm.yaml', 'crm'),
        'erp': (ROOT / 'erp/src/main/resources/foundgine', 'erp.yaml', 'erp'),
    }
    ok = True
    for name, directory in DOMAINS.items():
        compiled, docs = compile_domain(name, directory)
        base, root_file, folder = outputs[name]
        files = render_tree(name, compiled, root_file, folder)
        ok &= write_or_check(base, files, folder, args.check)
    if not ok:
        raise SystemExit(1)


if __name__ == '__main__':
    main()
