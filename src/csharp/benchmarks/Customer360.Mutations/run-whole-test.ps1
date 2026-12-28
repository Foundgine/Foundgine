# Both halves: the read questions, then the mutations. ./run-whole-test.ps1 [-Repeats N] [-SkipLlm]
param([int]$Repeats = 1, [switch]$SkipLlm)
$ErrorActionPreference = 'Stop'
& (Join-Path $PSScriptRoot '../Customer360.Agent/run-customer360-benchmark.ps1') -Repeats $Repeats -SkipLlm:$SkipLlm
& (Join-Path $PSScriptRoot 'run-customer360-mutations.ps1') -Repeats $Repeats -SkipLlm:$SkipLlm
