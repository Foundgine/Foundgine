# foundgine-codegen

<!-- foundgine-intro:start -->
## About Foundgine

[Foundgine](https://foundgine.io/) lets AI or any caller ask your business while your data rules stay in control. It is open source. The server side runs on .NET and Java. This is one part of the [Foundgine repository](https://github.com/Foundgine/Foundgine/blob/main/README.md).

**Start here:** read the [code generator guide](https://github.com/Foundgine/Foundgine/blob/main/codegen/README.md), then run the [.NET starter](https://github.com/Foundgine/Foundgine/blob/main/src/csharp/samples/Foundgine.SupplyChain/README.md) or [Java starter](https://github.com/Foundgine/Foundgine/blob/main/src/java/samples/foundgine-supply-chain/README.md).

### What Foundgine can do

The whole project offers the following. This package may provide only part of it; see the [full capability list](https://github.com/Foundgine/Foundgine/blob/main/README.md#capabilities).

- **Describe your business:** Models, fields, relationships and everyday names, in fluent code or YAML (.NET, Java); Semantic model versioning, and versioned runtimes that drain before retiring (.NET, Java); Code and contract generation from YAML (`foundgine-codegen`); you still write entity classes and host the API (Python tool for .NET, Java); Project setup command line (`init`, `generate`) (.NET); Build-time source generators and annotation processing (AOT-friendly) (.NET, Java).
- **Understand a request:** Discover what the current caller may ask for (.NET, Java); Match words to what you described, and ask for clarification instead of guessing (.NET, Java); Optional search-backed matching with Elasticsearch/OpenSearch or PostgreSQL pgvector (.NET, Java); PostgreSQL `pg_search` and Apache AGE retrieval (experimental) (.NET, Java).
- **Control access:** Identity supplied by your application; field, row and tenant rules checked on each request (.NET, Java); Signed, short-lived, single-use warrants with revocation (.NET, Java); Human approval for changes, including a second person (off unless you require it) (.NET, Java); Limits on request size and complexity (.NET, Java); Keycloak sign-in integration (.NET, Java).
- **Read and change data:** Reads with filtering, sorting, paging, related records and totals (support varies by provider) (.NET, Java); Changes with dry run, approved execution, safe retries (idempotency) and recovery (.NET, Java); Data providers: SQL, in-memory, and EF Core (.NET) or JPA (Java) (.NET, Java); Opt-in cache for authorized results, in process or in Redis/Valkey/Garnet (.NET, Java).
- **Connect callers:** HTTP, GraphQL and MCP endpoints (.NET, Java); AI agent integrations: Microsoft Agent Framework (.NET); AI agent and framework integrations: LangChain4j and Spring Boot (Java); Client SDKs that call a Foundgine server (Python, TypeScript, WebAssembly).
- **Run across systems:** Long-running workflows on Temporal, with approval steps (.NET, Java); One answer assembled from several services (federation) (.NET, Java); Event store and outbox for reliable delivery (.NET, Java); Change data capture over Kafka with Debezium (.NET); Records of decisions and audit events you can check (.NET, Java).
<!-- foundgine-intro:end -->

The Foundgine code generator as a Python library and command. It turns a YAML setup (entities, relationships, roles,
services and languages) into a solution. It is the same code that runs in your browser on the
[app generator](https://foundgine.io/spec-form/).

It is not the `foundgine` package, which is the client SDK.

## Install

```sh
pip install foundgine-codegen==@VERSION@
# or, from a clone of the repository
python tools/build-codegen-package.py && pip install codegen/package/dist/*.whl
```

Python 3.10 or later; the only dependency is PyYAML.

## Command

```sh
foundgine-codegen solution --from Shop-foundgine-yaml.zip --out shop     # the whole solution
foundgine-codegen contracts --definitions shop/definitions --name Shop --out contracts
foundgine-codegen init --path shop2 --lang both                          # start a workspace without the website
foundgine-codegen generate --path shop2                                  # create or update its .NET projects
```

`--from` takes the file the app generator downloads with **Download YAML (.zip)**, or any folder holding
`foundgine.yaml` and `definitions/`.

## Library

```python
from foundgine_codegen import generate_solution, read_setup

solution = generate_solution(read_setup("Shop-foundgine-yaml.zip"))
print(solution.app, solution.languages, len(solution.files))   # files: {path: bytes}
solution.write("shop")
```

A problem with the setup raises `SolutionError` with the compiler's messages.

Every run is a fresh solution built from the YAML. `--out` must be new or empty, and `definitions/Scenarios.ymal` is
rebuilt from the YAML, so hand edits to it are not carried into the new folder.

## What a solution holds

| Path | Contents | When |
|---|---|---|
| `foundgine.yaml`, `definitions/` | your setup | always |
| `dotnet/` | .NET solution: Definitions, Api and Tests projects | C# chosen |
| `generated/csharp/`, `generated/java/` | contract types, catalogue, entities, evidence types, handler interfaces | per chosen language |
| `generated/platform/` | compiled platform manifests | always |
| `generated/tests/` | scenario tests built from `definitions/Scenarios.ymal` | per chosen language |

## Limits

- Java gets types and a scenario runner; there is no generated Java API host yet.
- The interface, workflow and provider choices are recorded in `foundgine.yaml`; they do not each add adapter code.
- Federation samples are generated only from a repository checkout (`python codegen/generate.py`), because their
  generators copy host code from `src/federation`.
