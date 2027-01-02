param([string]$RepoRoot = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path)
$ErrorActionPreference = 'Stop'

# Keep the previous entry point. Use the same owner, constant, alias, signal and
# HyperOS scope checks as both distribution channels, including multi-target files.
& py -3 -B (Join-Path $RepoRoot 'tools/test-offline-coverage.py')
if ($LASTEXITCODE -ne 0) { throw 'LiquidTab adapter and scope verification failed' }
