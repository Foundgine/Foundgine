# Foundgine.Cli

```
dotnet tool install --global Foundgine.Cli
foundgine init --path shop --lang csharp
foundgine generate --path shop
```

`init` options: `--path`, `--lang csharp|java|both`, `--name`, `--from <folder|zip>`, `--generate`, `--yes`, `--dry-run`.
`generate` options: `--path`, `--yes`, `--force`, `--dry-run`.

Files under a `Generated/` folder are rewritten on each run and hash-locked in `foundgine.lock`. Edited ones are reported and kept
unless `--force`. Every other file is written once and is yours. Java project generation is not implemented yet.
