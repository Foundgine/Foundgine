# codegen: generate or copy the federation artifacts

Everything the federation generators produce is reachable from this folder, so you can either **copy it** or
**regenerate it** without knowing where the individual tools live.

```sh
pip install -r codegen/requirements.txt     # PyYAML only
python codegen/generate.py                  # validate and regenerate everything into codegen/output/
python codegen/generate.py --check          # verify only (what CI runs)
python codegen/generate.py --clean          # delete all generated code, keep the YAML, for a clean start
```

| In this folder | Purpose |
|---|---|
| [`GENERATOR-GUIDE.md`](GENERATOR-GUIDE.md) | **The generator guide: every command, flag, exit code and recipe** |
| `generate.py`, `generate.sh`, `generate.ps1` | The entry point and its shell wrappers |
| `requirements.txt` | Python dependency (PyYAML) |
| `definitions/<set>/` | The inputs: one folder per federation (`Customer360`, `SupplyChain`) |
| `output/<set>/` | The generated code of each set (`sync/`, `catalogs/`, `java/` and/or `csharp/`) with `SHA256SUMS`; the builds consume it; never edit by hand |

The only input is `codegen/definitions/<set>/`; each set is generated on its own. See the definition-sets section of the guide.
