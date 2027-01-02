# Shop comparison YAML source

The Shop comparison's source of truth is this folder. Do not edit generated Shop model, authorization, API-domain or Java JPA entity source files directly.

- `definitions/domains/shop/models/*.yaml` declares the semantic entities, properties, classifications and relationships.
- `definitions/domains/shop/integrations/*.yaml` declares PostgreSQL tables, keys and property-to-column mappings.
- `definitions/authorization.yaml` declares the actor claim binding, default-deny role grants and customer row filters.
- `codegen.yaml` declares language-specific target naming (including the Product `Title`/`ListPrice` to `Name`/`Price` projection).

Regenerate all contract output and the runtime adapters with:

```bash
python codegen/generate.py --only shop-comparison
```

Verify that generated output is current with:

```bash
python codegen/generate.py --only shop-comparison --check
```

`codegen/input/shop-comparison/generator/generate_runtime.py` emits the C# semantic/persistence model and authorization model for both the sample and performance benchmark, plus the Java semantic/persistence model, authorization model, API domain records and JPA entity classes. The generated source is checked by the repository codegen entry point.

Only host composition and protocol-specific behavior remain handwritten: JWT validation, warrant issuance, service registration, GraphQL/MCP adapters, and custom application operations. These are runtime integrations, not duplicate semantic, storage or authorization declarations.
