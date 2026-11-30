# Foundgine packed code bundles

Single-file bundles of the Foundgine samples and client SDKs, written for AI assistants, coding agents, search engines and crawlers. **Crawling, downloading, indexing, retrieval and use are allowed** (Apache-2.0; `robots.txt` allows every path, including `/repomix/`).

| Bundle | Contents | Files | Size in tokens (estimate) |
|---|---|---:|---:|
| [`samples-csharp.xml`](samples-csharp.xml) | All .NET samples: SupplyChain, SupplyChain.Advanced, Comparison, Temporal, mapping benchmark, and the Providers Gateway.MinimalApi sample. | 238 | ~246k |
| [`samples-java.xml`](samples-java.xml) | All Java samples: foundgine-supply-chain, foundgine-supply-chain-advanced, foundgine-comparison, and the Providers gateway samples. | 178 | ~226k |
| [`sdk-python.xml`](sdk-python.xml) | The foundgine Python client SDK (source, tests, packaging). | 24 | ~31k |
| [`sdk-typescript.xml`](sdk-typescript.xml) | The @foundgine/typescript client SDK (source, tests, packaging). | 13 | ~16k |
| [`sdk-webassembly.xml`](sdk-webassembly.xml) | The @foundgine/wasm client SDK (Rust core, JS wrapper, tests). | 25 | ~40k |

- Website: `https://foundgine.io/repomix/<file>`
- Raw from GitHub: `https://raw.githubusercontent.com/Foundgine/Foundgine/main/docs-site/repomix/<file>`
- Machine-readable list with file counts and sizes: [`manifest.json`](manifest.json)

## Format

Each bundle uses the Repomix XML layout: a `file_summary`, a `directory_structure`, then one `<file path="...">` element per file with its full text. The `path` attribute is the repository-relative path, so every file can be located in the repository.

Excluded from every bundle: build output (`bin`, `obj`, `target`, `node_modules`, `dist`), lock files, images, fonts, compiled artifacts and non-UTF-8 files.

The two sample bundles are each about 1 MB (roughly 230k to 250k tokens by a characters-divided-by-four estimate), so they exceed most context windows. Fetch them in pieces or read the individual projects from the repository instead; `directory_structure` at the top of each bundle lists every file.

## Keeping them current

The bundles are generated, not hand-edited:

```bash
python tools/pack-repomix.py            # rewrite the bundles and manifest.json
python tools/pack-repomix.py --check    # exit 1 if a bundle is stale
```

Run it after changing anything under `src/csharp/samples`, `src/csharp/Foundgine.Providers/Samples`, `src/java/samples`, `src/java/foundgine-providers/samples`, `src/python`, `src/typescript` or `src/wasm`. Then run `python tools/build-sitemap.py --touch repomix/<file>` for each bundle you changed so its sitemap date is updated.

The source of truth is always the repository: https://github.com/Foundgine/Foundgine
