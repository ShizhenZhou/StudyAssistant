#Requires -Version 5.1
$probe = 'import sys; print(1) if sys.version_info >= (3,11) else sys.exit(1)'
foreach ($candidate in @(Get-Command python.exe -CommandType Application -All -ErrorAction SilentlyContinue |
        Select-Object -ExpandProperty Source -Unique)) {
    try {
        $confirmed = & $candidate -I -B -c $probe 2>$null
        if ($LASTEXITCODE -eq 0 -and $confirmed -eq '1') { return $candidate }
    } catch {
        # A Windows app alias can exist on PATH without a usable interpreter.
    }
}
throw 'No working Python 3.11+ found on PATH.'
