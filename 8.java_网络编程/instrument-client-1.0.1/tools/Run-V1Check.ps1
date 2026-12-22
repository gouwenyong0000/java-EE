param(
    [ValidateSet('probe', 'deadline', 'soak')]
    [string]$Mode = 'probe',
    [ValidateRange(1, 604800)][int]$Seconds = 90,
    [ValidateRange(1, 64)][int]$Callers = 4,
    [ValidateRange(0, 10000)][int]$Cycles = 200,
    [switch]$Offline
)

# 直接执行项目中的 JUnit 用例。测试使用本机临时端口，无需启动独立仪器或预先编译。
$ErrorActionPreference = 'Stop'
$tests = switch ($Mode) {
    'probe'    { 'com.example.v1.**.*Test' }
    'deadline' { 'LifecycleAndLimitsTest,NetworkRegressionTest' }
    'soak'     { 'NetworkRegressionTest#concurrentCallersAreSerialized' }
}
$arguments = @('test', "-Dtest=$tests")
if ($Offline) { $arguments += '-o' }
if ($Mode -eq 'soak') { $arguments += "-Dv1.callers=$Callers" }

Push-Location -LiteralPath (Split-Path -Parent $PSScriptRoot)
try {
    $clock = [System.Diagnostics.Stopwatch]::StartNew()
    $round = 0
    do {
        $round++
        & mvn @arguments
        if ($LASTEXITCODE -ne 0) { throw "V1 $Mode failed in round $round (exit $LASTEXITCODE)" }

        # soak 每轮在新的测试进程中检查并发收发。时间上限只决定是否开始下一轮。
        if ($Mode -ne 'soak') { break }
        if ($Cycles -gt 0 -and $round -ge $Cycles) { break }
    } while ($clock.Elapsed.TotalSeconds -lt $Seconds)
    Write-Output "V1 $Mode passed ($round rounds)"
} finally {
    Pop-Location
}
