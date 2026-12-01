#Requires -Version 5.1
# Process-local environment; forwards structured arguments without embedding credentials.
$ErrorActionPreference = 'Stop'
$releaseArguments = @($args)
$releasePython = & (Join-Path $PSScriptRoot 'find-python.ps1')
. (Join-Path $PSScriptRoot 'codex-env.ps1')
& $releasePython -E -s -B (Join-Path $PSScriptRoot 'release.py') @releaseArguments
exit $LASTEXITCODE
