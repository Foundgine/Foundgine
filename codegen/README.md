# codegen: generate or copy the Customer360 federation artifacts

Everything the federation generators produce is reachable from this folder, so you can either **copy it** or
**regenerate it** without knowing where the individual tools live.

```sh
pip install -r codegen/requirements.txt     # PyYAML only
python codegen/generate.py                  # validate, regenerate everything, refresh codegen/snapshot/
python codegen/generate.py --check          # verify only (what CI runs)
python codegen/generate.py --clean          # delete all generated code, keep the YAML, for a clean start
```

| In this folder | Purpose |
|---|---|
| [`GENERATOR-GUIDE.md`](GENERATOR-GUIDE.md) | **The generator guide: every command, flag, exit code and recipe** |
| `generate.py`, `generate.sh`, `generate.ps1` | The entry point and its shell wrappers |
| `requirements.txt` | Python dependency (PyYAML) |
| `snapshot/` | Copy-paste-ready generated tree with `SHA256SUMS`; never edit by hand |

The only input is `src/federation/definitions/*.yaml`.
