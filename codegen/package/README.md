# foundgine-codegen

The Foundgine code generator as a Python library and command. It turns a YAML setup (entities, relationships, roles,
services and languages) into a solution. It is the same code that runs in your browser on the
[app generator](https://foundgine.io/spec-form/).

It is not the `foundgine` package, which is the client SDK.

## Install

```sh
pip install https://foundgine.io/assets/codegen/foundgine_codegen-@VERSION@-py3-none-any.whl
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
