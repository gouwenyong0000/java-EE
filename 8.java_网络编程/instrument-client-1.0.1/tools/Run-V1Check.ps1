param(
    [ValidateSet('probe', 'deadline', 'soak')]
    [string]$Mode = 'probe',
    [ValidateRange(1, 604800)][int]$Seconds = 90,
    [ValidateRange(1, 64)][int]$Callers = 4,
    [ValidateRange(0, 10000)][int]$Cycles = 200
)

$ErrorActionPreference = 'Stop'
$project = Split-Path -Parent $PSScriptRoot
$build = Join-Path $project 'target/v1-only'
$reports = Join-Path $build 'surefire-reports/TEST-*.xml'
$report = Get-ChildItem -Path $reports -ErrorAction SilentlyContinue | Select-Object -First 1
if (!$report) { throw 'Run mvn -Pv1-only test in the project root before starting the probes.' }

# Reuse the exact SLF4J API resolved by Maven. Omit the logging backend during load tests.
$entry = Select-String -LiteralPath $report.FullName -Pattern 'name="java.class.path"' | Select-Object -First 1
$jar = ([xml]$entry.Line).property.value -split [IO.Path]::PathSeparator |
    Where-Object { [IO.Path]::GetFileName($_) -like 'slf4j-api-*.jar' } | Select-Object -First 1
if (!$jar -or !(Test-Path -LiteralPath $jar)) { throw 'SLF4J API missing from the Maven test classpath.' }
$classpath = (Join-Path $build 'classes') + [IO.Path]::PathSeparator + $jar
$options = @('-Xmx128m', '-cp', $classpath)
if ($Mode -eq 'soak') {
    & java @options (Join-Path $PSScriptRoot 'V1Soak.java') $Seconds $Callers $Cycles
} elseif ($Mode -eq 'deadline') {
    & java @options (Join-Path $PSScriptRoot 'V1NetworkProbe.java') deadline
} else {
    & java @options (Join-Path $PSScriptRoot 'V1NetworkProbe.java')
}
if ($LASTEXITCODE -ne 0) { throw "V1 diagnostic process exited with $LASTEXITCODE" }
