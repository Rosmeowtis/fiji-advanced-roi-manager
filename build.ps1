param(
    [string]$FijiDir = "D:\zjgjs\Fiji.app",
    [switch]$Deploy
)

$ErrorActionPreference = "Stop"

$ProjectDir = Split-Path -Parent $MyInvocation.MyCommand.Path
$SrcMain = Join-Path $ProjectDir "src\main\java"
$ResMain = Join-Path $ProjectDir "src\main\resources"
$SrcTest = Join-Path $ProjectDir "src\test\java"
$TargetDir = Join-Path $ProjectDir "target"
$ClassesDir = Join-Path $TargetDir "classes"
$TestClassesDir = Join-Path $TargetDir "test-classes"
$JarName = "fiji-advanced-roi-manager-0.1.0-SNAPSHOT.jar"
$JarPath = Join-Path $TargetDir $JarName
$BundledJarPath = Join-Path $ProjectDir $JarName

function Assert-FijiNotRunning {
    $runningFiji = @(Get-Process -ErrorAction SilentlyContinue | Where-Object { $_.ProcessName -match 'fiji|imagej' })
    if ($runningFiji.Count -gt 0) {
        $names = ($runningFiji | ForEach-Object { "$($_.ProcessName) (PID $($_.Id))" }) -join ', '
        throw "Fiji is running: $names. Close Fiji before deploying; replacing a plugin JAR under a running JVM breaks classes that were not loaded yet."
    }
}

function Deploy-PluginJar {
    param([Parameter(Mandatory = $true)][string]$JarSource)
    Assert-FijiNotRunning
    $PluginsDir = Join-Path $FijiDir "plugins"
    if (-not (Test-Path -LiteralPath $PluginsDir -PathType Container)) {
        throw "Fiji plugins directory not found: $PluginsDir. Pass -FijiDir pointing to your Fiji.app directory."
    }
    if (-not (Test-Path -LiteralPath $JarSource -PathType Leaf)) {
        throw "Plugin JAR not found: $JarSource"
    }
    $Dest = Join-Path $PluginsDir $JarName
    Copy-Item -LiteralPath $JarSource -Destination $Dest -Force
    Write-Host "Deployed to $Dest"
}

# Packaged release: this script and the JAR sit side by side without a source tree.
if (-not (Test-Path -LiteralPath $SrcMain -PathType Container)) {
    Write-Host "Running in packaged install mode (no source tree found)."
    if (-not (Test-Path -LiteralPath $BundledJarPath -PathType Leaf)) {
        throw "Bundled JAR not found next to build.ps1: $BundledJarPath. Extract the complete package zip or run from a source checkout."
    }
    if (-not $Deploy) {
        Write-Host "Bundled JAR: $BundledJarPath"
        Write-Host ("Install with: powershell -ExecutionPolicy Bypass -File `"{0}`" -FijiDir `"<path-to-Fiji.app>`" -Deploy" -f $PSCommandPath)
        return
    }
    Deploy-PluginJar -JarSource $BundledJarPath
    return
}

$IjJar = Get-ChildItem (Join-Path $FijiDir "jars") -Filter "ij-*.jar" | Sort-Object Name -Descending | Select-Object -First 1
if (-not $IjJar) {
    throw "Could not find ij-*.jar in $FijiDir\jars"
}
$GsonJar = Get-ChildItem (Join-Path $FijiDir "jars") -Filter "gson-*.jar" | Sort-Object Name -Descending | Select-Object -First 1
if (-not $GsonJar) {
    throw "Could not find gson-*.jar in $FijiDir\jars"
}

$CompileCp = "$($IjJar.FullName);$($GsonJar.FullName)"
Write-Host "Using classpath: $CompileCp"

if (Test-Path $ClassesDir) { Remove-Item -Recurse -Force $ClassesDir }
if (Test-Path $TestClassesDir) { Remove-Item -Recurse -Force $TestClassesDir }
New-Item -ItemType Directory -Force -Path $ClassesDir | Out-Null
New-Item -ItemType Directory -Force -Path $TestClassesDir | Out-Null

$MainSources = Get-ChildItem -Path $SrcMain -Recurse -Filter "*.java" | Select-Object -ExpandProperty FullName
if (-not $MainSources) {
    throw "No main Java sources found under $SrcMain"
}

$MainArgFile = Join-Path $TargetDir "main_sources.txt"
$MainSources | ForEach-Object { "`"$_`"" -replace '\\', '/' } | Set-Content -Path $MainArgFile -Encoding ASCII

Write-Host "Compiling $($MainSources.Count) main source files (--release 8)..."
& javac --release 8 -encoding UTF-8 -Xlint:unchecked -cp $CompileCp -d $ClassesDir "@$MainArgFile"
if ($LASTEXITCODE -ne 0) {
    throw "Main compilation failed with exit code $LASTEXITCODE"
}

if (Test-Path $ResMain) {
    Copy-Item -Path (Join-Path $ResMain "*") -Destination $ClassesDir -Recurse -Force
}

Write-Host "Packaging $JarPath..."
if (Test-Path $JarPath) { Remove-Item -Force $JarPath }
& jar cf $JarPath -C $ClassesDir .
if ($LASTEXITCODE -ne 0) {
    throw "jar packaging failed with exit code $LASTEXITCODE"
}

if (Test-Path $SrcTest) {
    $TestSources = Get-ChildItem -Path $SrcTest -Recurse -Filter "*.java" | Select-Object -ExpandProperty FullName
    if ($TestSources) {
        $TestArgFile = Join-Path $TargetDir "test_sources.txt"
        $TestSources | ForEach-Object { "`"$_`"" -replace '\\', '/' } | Set-Content -Path $TestArgFile -Encoding ASCII
        $TestCp = "$JarPath;$CompileCp"
        Write-Host "Compiling $($TestSources.Count) test source files (--release 8)..."
        & javac --release 8 -encoding UTF-8 -cp $TestCp -d $TestClassesDir "@$TestArgFile"
        if ($LASTEXITCODE -ne 0) {
            throw "Test compilation failed with exit code $LASTEXITCODE"
        }

        $RunCp = "$TestClassesDir;$JarPath;$CompileCp"
        Write-Host "Running tests on system java..."
        & java "-Djava.awt.headless=true" -cp $RunCp io.imager.arm.AllTests
        if ($LASTEXITCODE -ne 0) {
            throw "System java tests failed with exit code $LASTEXITCODE"
        }

        $FijiJava = Get-ChildItem (Join-Path $FijiDir "java") -Recurse -Filter "java.exe" -ErrorAction SilentlyContinue | Select-Object -First 1
        if ($FijiJava) {
            Write-Host "Running tests on Fiji bundled Java ($($FijiJava.FullName))..."
            & $FijiJava.FullName "-Djava.awt.headless=true" -cp $RunCp io.imager.arm.AllTests
            if ($LASTEXITCODE -ne 0) {
                throw "Fiji bundled Java tests failed with exit code $LASTEXITCODE"
            }
        } else {
            Write-Warning "Fiji bundled java.exe not found under $FijiDir\java"
        }
    }
}

if ($Deploy) {
    Deploy-PluginJar -JarSource $JarPath
} else {
    Write-Host "Build verified successfully (not deployed; pass -Deploy to copy into $FijiDir\plugins)."
}
