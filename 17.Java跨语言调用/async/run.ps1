param(
    [string]$Jdk = $env:JAVA_HOME,
    [ValidateSet("all","jni","jna","ffm")][string]$Mode = "all"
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
        Invoke-LabTool $javac @("-d","target","-h","target","Session.java","Demo.java","JniSession.java")
        Invoke-LabTool gcc @("-std=c11","-pthread","-shared","-Itarget","-I$Jdk/include","-I$Jdk/include/win32","worker.c","bridge.c","-o","target/workerjni.dll")
        Invoke-LabTool $java @("--enable-native-access=ALL-UNNAMED","-Xcheck:jni","-cp","target","JniSession")
    }
    if ($Mode -ne "jni") {
        Invoke-LabTool gcc @("-std=c11","-pthread","-shared","worker.c","-o","target/worker.dll")
    }
    if ($Mode -in "all","jna") {
        if (!(Test-Path "../jna/target/dependency/jna-5.16.0.jar")) {
            Invoke-LabTool mvn @("-q","-f","../jna/pom.xml","org.apache.maven.plugins:maven-dependency-plugin:3.3.0:copy-dependencies")
        }
        $cp = "target;../jna/target/dependency/jna-5.16.0.jar"
        Invoke-LabTool $javac @("-cp",$cp,"-d","target","Session.java","Demo.java","JnaSession.java")
        Invoke-LabTool $java @("--enable-native-access=ALL-UNNAMED","-cp",$cp,"JnaSession")
    }
    if ($Mode -in "all","ffm") {
        Invoke-LabTool $javac @("--release","22","-d","target","Session.java","Demo.java","FfmSession.java")
        Invoke-LabTool $java @("--enable-native-access=ALL-UNNAMED","-cp","target","FfmSession")
    }
} finally {
    Pop-Location
}
