<#
.SYNOPSIS
  Pins container images to immutable @sha256 digests (fixes OpenSSF Scorecard "Pinned-Dependencies").

.DESCRIPTION
  Rewrites, in place:
    - FROM lines in Dockerfiles            FROM image:tag        -> FROM image:tag@sha256:...
    - "docker pull image:tag" in workflows
    - "image: image:tag" in docker-compose files
  The tag is kept for readability and Dependabot (docker / docker-compose ecosystems) bumps tag + digest together.
  Requires Docker with buildx and network access to the registries.

.EXAMPLE
  .\tools\pin-docker-digests.ps1 -DryRun   # show what would change
  .\tools\pin-docker-digests.ps1           # apply
#>
param([switch]$DryRun)

$ErrorActionPreference = 'Stop'
$root  = Resolve-Path (Join-Path $PSScriptRoot '..')
$cache = @{}

function Get-Digest([string]$ref) {
    if ($cache.ContainsKey($ref)) { return $cache[$ref] }
    $out = docker buildx imagetools inspect $ref 2>&1
    if ($LASTEXITCODE -ne 0) { throw "Could not inspect '$ref': $out" }
    $m = [regex]::Match(($out -join "`n"), '(?m)^Digest:\s+(sha256:[0-9a-f]{64})')
    if (-not $m.Success) { throw "No digest found for '$ref'" }
    $cache[$ref] = $m.Groups[1].Value
    return $cache[$ref]
}

function Pin([string]$ref) {
    if ($ref -match '@sha256:' -or $ref -match '[\$\{\}]' -or $ref -eq 'scratch') { return $ref }
    return "$ref@$(Get-Digest $ref)"
}

$skip = '\\(node_modules|target|\.git|bin|obj)\\'
$changed = 0

function Save([string]$path, [string]$old, [string]$new) {
    if ($old -ceq $new) { return }
    $script:changed++
    Write-Host ("{0} {1}" -f $(if ($DryRun) { 'would update' } else { 'updated' }), $path.Substring($root.Path.Length + 1))
    if (-not $DryRun) { [System.IO.File]::WriteAllText($path, $new, (New-Object System.Text.UTF8Encoding($false))) }
}

# 1. Dockerfiles
Get-ChildItem $root -Recurse -File -Filter 'Dockerfile*' |
  Where-Object { $_.FullName -notmatch $skip } | ForEach-Object {
    $text = [System.IO.File]::ReadAllText($_.FullName)
    $stages = @{}
    $lines = $text -split "(?<=\n)"
    $new = foreach ($line in $lines) {
        $m = [regex]::Match($line, '^(?<p>FROM\s+(?:--\S+\s+)*)(?<img>\S+)(?<rest>.*)$', 'IgnoreCase')
        if ($m.Success) {
            $img = $m.Groups['img'].Value
            if (-not $stages.ContainsKey($img.ToLower())) { $img = Pin $img }
            $as = [regex]::Match($m.Groups['rest'].Value, '\s+AS\s+(\S+)', 'IgnoreCase')
            if ($as.Success) { $stages[$as.Groups[1].Value.ToLower()] = $true }
            $m.Groups['p'].Value + $img + $m.Groups['rest'].Value
        } else { $line }
    }
    Save $_.FullName $text ($new -join '')
}

# 2. docker pull in workflows
Get-ChildItem (Join-Path $root '.github/workflows') -File -Include *.yml,*.yaml -Recurse | ForEach-Object {
    $text = [System.IO.File]::ReadAllText($_.FullName)
    $new = [regex]::Replace($text, '(?<=docker pull\s+"?)(?<img>[A-Za-z0-9._/-]+:[A-Za-z0-9._-]+)', {
        param($m) Pin $m.Groups['img'].Value })
    # image="postgres:17-alpine" assignments that feed `docker pull "$image"`
    $new = [regex]::Replace($new, '(?m)^(\s*image=")(?<img>[A-Za-z0-9._/-]+:[A-Za-z0-9._-]+)(")', {
        param($m) $m.Groups[1].Value + (Pin $m.Groups['img'].Value) + $m.Groups[3].Value })
    Save $_.FullName $text $new
}

# 3. docker-compose images
Get-ChildItem $root -Recurse -File -Include 'docker-compose*.yml','compose*.yml' |
  Where-Object { $_.FullName -notmatch $skip } | ForEach-Object {
    $text = [System.IO.File]::ReadAllText($_.FullName)
    $new = [regex]::Replace($text, '(?m)^(\s*image:\s*)(?<img>[A-Za-z0-9._/-]+:[A-Za-z0-9._-]+)(\s*)$', {
        param($m) $m.Groups[1].Value + (Pin $m.Groups['img'].Value) + $m.Groups[3].Value })
    Save $_.FullName $text $new
}

Write-Host "`n$changed file(s) $(if ($DryRun) {'would change'} else {'changed'})."
