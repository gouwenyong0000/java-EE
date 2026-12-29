param(
    [string]$Jdk = $env:JAVA_HOME,
    [ValidateSet("all","jni","jna","ffm")][string]$Mode = "all",
    [switch]$Bench
)
$ErrorActionPreference = "Stop"
function Invoke-LabTool {
    param([string]$Tool, [string[]]$Arguments)
    & $Tool @Arguments
    if ($LASTEXITCODE -ne 0) { throw "$Tool failed ($LASTEXITCODE)" }
}
Push-Location $PSScriptRoot
try {
    if (!$Jdk) { throw "Set JAVA_HOME or pass -Jdk" }
    $javac = Join-Path $Jdk "bin/javac.exe"
    $java = Join-Path $Jdk "bin/java.exe"
    New-Item -ItemType Directory -Force target | Out-Null
    if ($Mode -in "all","jni") {
        Invoke-LabTool $javac @("-d","target","-h","target","Pipeline.java","Demo.java","JniStream.java")
        Invoke-LabTool gcc @("-O2","-std=c11","-pthread","-shared","-Itarget","-I$Jdk/include","-I$Jdk/include/win32","stream.c","bridge.c","-o","target/streamjni.dll")
        Invoke-LabTool $java @("--enable-native-access=ALL-UNNAMED","-Xcheck:jni","-cp","target","JniStream")
        if ($Bench) { Invoke-LabTool $java @("--enable-native-access=ALL-UNNAMED","-cp","target","JniStream","bench") }
    }
    if ($Mode -ne "jni") {
        Invoke-LabTool gcc @("-O2","-std=c11","-pthread","-shared","stream.c","-o","target/stream.dll")
    }
    if ($Mode -in "all","jna") {
        if (!(Test-Path "../jna/target/dependency/jna-5.16.0.jar")) {
            Invoke-LabTool mvn @("-q","-f","../jna/pom.xml","org.apache.maven.plugins:maven-dependency-plugin:3.3.0:copy-dependencies")
        }
        $cp = "target;../jna/target/dependency/jna-5.16.0.jar"
        Invoke-LabTool $javac @("-cp",$cp,"-d","target","Pipeline.java","Demo.java","JnaStream.java")
        Invoke-LabTool $java @("--enable-native-access=ALL-UNNAMED","-cp",$cp,"JnaStream")
        if ($Bench) { Invoke-LabTool $java @("--enable-native-access=ALL-UNNAMED","-cp",$cp,"JnaStream","bench") }
    }
    if ($Mode -in "all","ffm") {
        Invoke-LabTool $javac @("--release","22","-d","target","Pipeline.java","Demo.java","FfmStream.java")
        Invoke-LabTool $java @("--enable-native-access=ALL-UNNAMED","-cp","target","FfmStream")
        if ($Bench) { Invoke-LabTool $java @("--enable-native-access=ALL-UNNAMED","-cp","target","FfmStream","bench") }
    }
} finally {
    Pop-Location
}
