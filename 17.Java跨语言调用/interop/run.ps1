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
        Invoke-LabTool $javac @("-d","target","-h","target","Lab.java","JniLab.java")
        Invoke-LabTool gcc @("-shared","-Itarget","-I$Jdk/include","-I$Jdk/include/win32","lab.c","adapter.c","-o","target/labjni.dll")
        Invoke-LabTool $java @("--enable-native-access=ALL-UNNAMED","-Xcheck:jni","-cp","target","JniLab")
    }
    if ($Mode -ne "jni") {
        Invoke-LabTool gcc @("-shared","lab.c","-o","target/lab.dll")
    }
    if ($Mode -in "all","jna") {
        if (!(Test-Path "../jna/target/dependency/jna-5.16.0.jar")) {
            Invoke-LabTool mvn @("-q","-f","../jna/pom.xml","org.apache.maven.plugins:maven-dependency-plugin:3.3.0:copy-dependencies")
        }
        $cp = "target;../jna/target/dependency/jna-5.16.0.jar"
        Invoke-LabTool $javac @("-cp",$cp,"-d","target","Lab.java","JnaLab.java")
        Invoke-LabTool $java @("--enable-native-access=ALL-UNNAMED","-cp",$cp,"JnaLab")
    }
    if ($Mode -in "all","ffm") {
        Invoke-LabTool $javac @("--release","22","-d","target","Lab.java","FfmLab.java")
        Invoke-LabTool $java @("--enable-native-access=ALL-UNNAMED","-cp","target","FfmLab")
    }
} finally {
    Pop-Location
}
