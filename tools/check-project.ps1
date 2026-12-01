#Requires -Version 5.1
param([string[]]$TestClass = @(), [switch]$Compile, [switch]$Plan, [ValidateSet("main", "compat")][string]$Distribution = "main")
$ErrorActionPreference = 'Stop'
$projectPython = & (Join-Path $PSScriptRoot 'find-python.ps1')
$checkArguments = @('-B', (Join-Path $PSScriptRoot 'local_checks.py'), '--distribution', $Distribution)
foreach ($selector in $TestClass) { $checkArguments += @('--test-class', $selector) }
if ($Compile) { $checkArguments += '--compile' }
if ($Plan) {
    & $projectPython @checkArguments --plan
    exit $LASTEXITCODE
}
if ($Compile -or $TestClass.Count -gt 0) { . (Join-Path $PSScriptRoot 'codex-env.ps1') }
& $projectPython @checkArguments
exit $LASTEXITCODE
